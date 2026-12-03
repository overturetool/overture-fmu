package org.overturetool.fmi.fmu.unifmu;

import com.fujitsu.vdmj.lex.LexLocation;
import com.fujitsu.vdmj.tc.definitions.*;
import com.fujitsu.vdmj.tc.expressions.TCNewExpression;
import com.fujitsu.vdmj.tc.expressions.TCStringLiteralExpression;
import com.fujitsu.vdmj.tc.lex.TCNameToken;
import com.fujitsu.vdmj.tc.types.*;
import org.overturetool.fmi.vdm.annotations.TCScalarVariableAnnotation;
import org.overturetool.fmi.fmu.unifmu.model.VdmFmiModel;
import org.intocps.unifmu.model.fmi2.Fmi2Model.Fmi2Status;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipFile;

public class FmuPacker {

    public enum Type {
        Real, Integer, Boolean, String
    }

    public enum Variability {
        constant, discrete, continuous, tunable, fixed
    }

    public enum Causality {
        parameter, calculatedParameter, input, output, local, independent
    }

    public record ScalarVariable(int valueReference, String name, Type type, Variability variability,
                                 Causality causality, TCDefinition definition, Object initialValue,
                                 String modelDescriptionName) {
        public ScalarVariable(int valueReference, String name, Type type, Variability variability,
                              Causality causality, TCDefinition definition, Object initialValue) {
            this(valueReference, name, type, variability, causality, definition, initialValue, null);
        }
    }

    private static final String MODEL_DESCRIPTION_TEMPLATE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <fmiModelDescription fmiVersion="2.0"
                                 modelName="%s"
                                 guid="%s"
                                 generationTool="overture-fmu"
                                 generationDateAndTime="%s"
                                 variableNamingConvention="flat"
                                 numberOfEventIndicators="0">
              <CoSimulation modelIdentifier="%s"
                            needsExecutionTool="true"
                            canHandleVariableCommunicationStepSize="true"
                            canInterpolateInputs="false"
                            maxOutputDerivativeOrder="0"
                            canRunAsynchronuously="false"
                            canBeInstantiatedOnlyOncePerProcess="true"
                            canNotUseMemoryManagementFunctions="true"
                            canGetAndSetFMUstate="false"
                            canSerializeFMUstate="false"
                            providesDirectionalDerivative="false"/>
              <LogCategories>
            %s
              </LogCategories>
              <ModelVariables>
            %s
              </ModelVariables>
              <ModelStructure>
            %s
              </ModelStructure>
            </fmiModelDescription>
            """;
    private static final String MAIN_CLASS = "org.intocps.unifmu.Main";
    private static final String MODEL_IMPL_CLASS = "org.overturetool.fmi.fmu.unifmu.model.VdmRuntimeFmiModel";
    private static final String UNIFMU_MESSAGES_LOG_CATEGORY = "logUnifmuMessages";
    private static final String UNIFMU_MESSAGES_LOG_DESCRIPTION =
            "Messages related to internal UniFMU functionality. Enabling this category is required for distributed UniFMUs.";

    public static List<ScalarVariable> getScalarVariables(final List<Path> discoveredVdmrtFiles) throws Exception {
        VdmjUtils.init();
        var res = VdmjUtils.parse(discoveredVdmrtFiles);
        if (res.getValue()) {
            var astClassList = res.getKey();
            var tcRes = VdmjUtils.typeCheck(astClassList);
            if (!tcRes.getKey()) {
                throw new IllegalArgumentException("VDM specification failed type checking; see diagnostics above.");
            }
            return getScalarVariables(tcRes.getValue());
        }
        throw new IllegalArgumentException("VDM specification failed parsing; see diagnostics above.");
    }/**/


    public static List<ScalarVariable> getScalarVariables(TCClassList tcClassList) {
        var hwiTypeDef = tcClassList.findType(new TCNameToken(null, "CLASS", "HardwareInterface"));

        if (hwiTypeDef == null) {
            return null;
        }

        var scalarVariables = new ArrayList<ScalarVariable>();
        VdmSettings.parameters().stream().map(VdmSettings.Parameter::scalarVariable).forEach(scalarVariables::add);

        // Collect value definitions with @ScalarVariable annotations (TCLocalDefinition.valueDefinition)
        var valueDefsList = tcClassList.stream().flatMap(c -> c.getDefinitions().stream()).filter(d -> d instanceof TCLocalDefinition).filter(d -> {
            TCLocalDefinition ld = (TCLocalDefinition) d;
            return ld.valueDefinition != null && ld.valueDefinition.annotations != null && ld.valueDefinition.annotations.stream().anyMatch(a -> a instanceof TCScalarVariableAnnotation);
        }).map(d -> Map.entry(d, d.location.file.getAbsolutePath())).toList();

        // Collect instance variable definitions with @ScalarVariable annotations (TCInstanceVariableDefinition)
        var instanceVarsList = tcClassList.stream().flatMap(c -> c.getDefinitions().stream()).filter(d -> d instanceof TCInstanceVariableDefinition).filter(def -> def.annotations != null && def.annotations.stream().anyMatch(a -> a instanceof TCScalarVariableAnnotation)).map(def -> Map.entry(def, def.location.file.getAbsolutePath())).toList();

        // Combine both lists
        var annotatedDefs = new ArrayList<Map.Entry<TCDefinition, String>>();
        annotatedDefs.addAll(valueDefsList);
        annotatedDefs.addAll(instanceVarsList);

        // Sort by file path, then by line number
        annotatedDefs.sort((e1, e2) -> {
            int fileCompare = e1.getValue().compareTo(e2.getValue());
            if (fileCompare != 0) return fileCompare;
            return Integer.compare(e1.getKey().location.startLine, e2.getKey().location.startLine);
        });
        var systemClass = tcClassList.stream().filter(c -> c instanceof TCSystemDefinition).findFirst();
        var systemClassHardwareInterfaceVar = tcClassList.stream().filter(c -> c instanceof TCSystemDefinition).findFirst().flatMap(def -> def.definitions.stream().filter(d -> d instanceof TCInstanceVariableDefinition && d.getType() instanceof TCClassType && ((TCClassType) d.getType()).classdef == hwiTypeDef).findFirst());
        if (systemClass.isEmpty() || systemClassHardwareInterfaceVar.isEmpty()) {
            return Collections.emptyList();
        }

        // Create scalar variables from sorted definitions
        int valueReference = VdmSettings.MODEL_REFERENCE_START;
        for (var entry : annotatedDefs) {
            TCDefinition def = entry.getKey();
            Type type = inferType(def.getType());
            Variability variability = Variability.continuous;
            Causality causality = Causality.local;
            Object initialValue = null;
            String modelDescriptionName = null;

            var annotations = def instanceof TCLocalDefinition ? ((TCLocalDefinition) def).valueDefinition.annotations : def.annotations;
            // Extract causality and variability from annotation if available
            if (annotations != null) {
                for (var ann : annotations) {
                    if (ann instanceof TCScalarVariableAnnotation scalarAnn) {
                        int argumentOffset = scalarAnn.args.size() == 3 ? 1 : 0;
                        if (scalarAnn.args.size() > argumentOffset) {
                            causality = parseCausality(scalarAnn.args.get(argumentOffset));
                        }
                        if (scalarAnn.args.size() >= argumentOffset + 2) {
                            variability = parseVariability(scalarAnn.args.get(argumentOffset + 1));
                        }
                        if (scalarAnn.args.size() == 3 && scalarAnn.args.getFirst() instanceof TCStringLiteralExpression nameExpression) {
                            modelDescriptionName = nameExpression.value.value;
                        }
                    }
                }
            }
            String name = null;
            switch (causality) {
                case parameter, calculatedParameter -> {
                    name = def.name.getExplicit(true).toString().replace("`", ".");
                }
                case input, output, local, independent -> {
                    name = systemClass.get().name.getName() + "." + systemClassHardwareInterfaceVar.get().name.getName() + "." + def.name.getExplicit(false).toString().replace("`", ".");
                }
            }

            if (entry.getKey() instanceof TCLocalDefinition vdef) {
                if (vdef.valueDefinition != null && vdef.valueDefinition.exp instanceof TCNewExpression newExpr && newExpr.args != null && !newExpr.args.isEmpty()) {
                    initialValue = newExpr.args.getFirst().toString();
                }

            } else if (entry.getKey() instanceof TCInstanceVariableDefinition idef) {
                if (idef.expression != null && idef.expression instanceof TCNewExpression newExpr && newExpr.args != null && !newExpr.args.isEmpty()) {
                    initialValue = newExpr.args.getFirst().toString();
                }
            }


            scalarVariables.add(new ScalarVariable(valueReference++, name, type, variability, causality, def, initialValue, modelDescriptionName));
        }

        return scalarVariables;
    }

    final static Map<TCType, Type> vdmFmiTypeMapping = Map.of(
            new TCRealType(new LexLocation(new File(""), "", 0, 0, 0, 0)), Type.Real,
            new TCIntegerType(new LexLocation(new File(""), "", 0, 0, 0, 0)), Type.Integer,
            new TCBooleanType(new LexLocation(new File(""), "", 0, 0, 0, 0)), Type.Boolean,
            new TCSeqType(new LexLocation(new File(""), "", 0, 0, 0, 0), new TCCharacterType(new LexLocation(new File(""), "", 0, 0, 0, 0))), Type.String
    );

    private static Type inferType(com.fujitsu.vdmj.tc.types.TCType vdmType) {

        if (vdmType instanceof TCClassType classType) {
            var valueDef = classType.classdef.definitions.stream().filter(d -> d instanceof TCInstanceVariableDefinition ivd && ivd.name.getName().equals("value")).filter(Objects::nonNull).map(def -> def.getType()).filter(Objects::nonNull).findFirst();

            if (valueDef.isPresent()) {
                for (var entry : vdmFmiTypeMapping.entrySet()) {
                    if (entry.getKey().equals(valueDef.get())) {
                        return entry.getValue();
                    }
                }
            }
        }
        return null;
    }

    private static Causality parseCausality(com.fujitsu.vdmj.tc.expressions.TCExpression expr) {
        String val = expr.toString().toLowerCase();
        if (val.contains("input")) return Causality.input;
        if (val.contains("output")) return Causality.output;
        if (val.contains("parameter")) return Causality.parameter;
        if (val.contains("calculatedparameter")) return Causality.calculatedParameter;
        if (val.contains("local")) return Causality.local;
        return Causality.local;
    }

    private static Variability parseVariability(com.fujitsu.vdmj.tc.expressions.TCExpression expr) {
        String val = expr.toString().toLowerCase();
        if (val.contains("discrete")) return Variability.discrete;
        if (val.contains("fixed")) return Variability.fixed;
        if (val.contains("continuous")) return Variability.continuous;
        if (val.contains("constant")) return Variability.constant;
        if (val.contains("tunable")) return Variability.tunable;
        return Variability.continuous;
    }

    public static String createModelDescription(String modelName, List<ScalarVariable> scalarVariables) {
        Objects.requireNonNull(modelName, "modelName");
        List<ScalarVariable> safeScalars = Objects.requireNonNullElseGet(scalarVariables, List::of);
        Set<String> names = new HashSet<>();
        for (ScalarVariable scalar : safeScalars) {
            String name = Objects.requireNonNullElse(scalar.modelDescriptionName(), scalar.name());
            if (!names.add(name)) {
                throw new IllegalArgumentException("Duplicate FMI scalar variable name: " + name);
            }
        }

        String scalarXml = safeScalars.stream()
                .map(FmuPacker::toScalarVariableXml)
                .collect(Collectors.joining("\n"));

        String outputEntries = java.util.stream.IntStream.range(0, safeScalars.size())
                .filter(index -> safeScalars.get(index).causality() == Causality.output)
                .mapToObj(index -> "      <Unknown index=\"" + (index + 1) + "\" dependencies=\"\"/>")
                .collect(Collectors.joining("\n"));
        String outputsXml = outputEntries.isEmpty() ? "" : "    <Outputs>\n" + outputEntries + "\n    </Outputs>";

        return MODEL_DESCRIPTION_TEMPLATE.formatted(
                escapeXml(modelName),
                UUID.randomUUID(),
                Instant.now().toString(),
                escapeXml(modelName),
                createLogCategoriesXml(),
                scalarXml.isEmpty() ? "" : scalarXml + "\n",
                outputsXml
        );
    }

    private static String createLogCategoriesXml() {
        var categories = new LinkedHashSet<String>();
        Arrays.stream(Fmi2Status.values())
                .filter(status -> status != Fmi2Status.OK)
                .map(status -> "logStatus" + status.name())
                .forEach(categories::add);
        categories.add(UNIFMU_MESSAGES_LOG_CATEGORY);
        Arrays.stream(VdmFmiModel.LogCategory.values())
                .map(VdmFmiModel.LogCategory::categoryName)
                .forEach(categories::add);

        return categories.stream()
                .map(category -> {
                    String description = category.equals(UNIFMU_MESSAGES_LOG_CATEGORY)
                            ? " description=\"" + escapeXml(UNIFMU_MESSAGES_LOG_DESCRIPTION) + "\""
                            : "";
                    return "    <Category name=\"" + escapeXml(category) + "\"" + description + " />";
                })
                .collect(Collectors.joining("\n"));
    }

    public static Path packageFmu(Path vdmModelPath, Path outputDirectory, String fmuName) throws Exception {
        return packageFmu(vdmModelPath, outputDirectory, fmuName, null);
    }

    public static Path packageFmu(Path vdmModelPath, Path outputDirectory, String fmuName,
                                  Integer debugPort) throws Exception {
        if (debugPort != null) {
            validateDebugPort(debugPort);
        }

        Path normalizedModelPath = vdmModelPath.toAbsolutePath().normalize();
        Path normalizedOutputDir = outputDirectory.toAbsolutePath().normalize();
        if (fmuName.endsWith(".fmu")) {
            fmuName = fmuName.substring(0, fmuName.length() - 4);
        }
        if (!fmuName.matches("[A-Za-z_][A-Za-z0-9_-]*")) {
            throw new IllegalArgumentException("FMU name must start with a letter or underscore and contain only letters, digits, underscores or hyphens.");
        }
        if (normalizedOutputDir.startsWith(normalizedModelPath)) {
            throw new IllegalArgumentException("Output directory must be outside the model directory.");
        }

        List<Path> discoveredVdmrtFiles = discoverModelFiles(normalizedModelPath);
        if (discoveredVdmrtFiles.isEmpty()) {
            throw new IllegalArgumentException("No .vdmrt files found in " + normalizedModelPath);
        }
        List<ScalarVariable> scalarVariables = getScalarVariables(discoveredVdmrtFiles);
        if (scalarVariables == null || scalarVariables.isEmpty()) {
            throw new IllegalArgumentException("No FMI variables found. Define an annotated HardwareInterface connected to the system class.");
        }
        String modelDescription = createModelDescription(fmuName, scalarVariables);
        Files.createDirectories(normalizedOutputDir);

        Path archive = normalizedOutputDir.resolve(fmuName + ".fmu");
        Path temporary = Files.createTempFile(normalizedOutputDir, ".vdmfmu-", ".tmp");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                addDirectoryEntry(zip, "binaries/");
                addDirectoryEntry(zip, "resources/");
                addFile(zip, "modelDescription.xml", modelDescription.getBytes(StandardCharsets.UTF_8));

                copyNativeBinaries(zip, fmuName);
                copyModelResources(zip, normalizedModelPath, "resources/");
                try (InputStream logging = FmuPacker.class.getResourceAsStream("/log4j2.xml")) {
                    if (logging == null) {
                        throw new IOException("Bundled log4j2.xml is missing");
                    }
                    addFile(zip, "resources/log4j2.xml", logging.readAllBytes());
                }
                RuntimeArtifact runtimeArtifact = copyRuntimeArtifact(zip, "resources/");
                addFile(zip, "resources/launch.toml",
                        createLaunchToml(runtimeArtifact, debugPort).getBytes(StandardCharsets.UTF_8));
            }
            Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }

        return archive;
    }

    public static void main(String[] args) throws Exception {
        // Keep the original three-positional-argument invocation working for existing scripts.
        if (args.length >= 3 && !Set.of("init", "pack", "update", "view-rtlog").contains(args[0])
                && !args[0].startsWith("-")) {
            List<String> translated = new ArrayList<>(List.of("pack", args[0], "--output", args[1], "--name", args[2]));
            translated.addAll(Arrays.asList(args).subList(3, args.length));
            args = translated.toArray(String[]::new);
        }
        int result = FmuCli.execute(args);
        if (result != 0) {
            System.exit(result);
        }
    }

    private static int validateDebugPort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Debug port must be between 1 and 65535: " + port);
        }
        return port;
    }

    private static List<Path> discoverModelFiles(Path modelPath) throws IOException {
        if (Files.isDirectory(modelPath)) {
            try (Stream<Path> paths = Files.walk(modelPath)) {
                return paths.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName() != null && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".vdmrt"))
                        .sorted()
                        .toList();
            }
        }
        if (Files.isRegularFile(modelPath)) {
            return List.of(modelPath);
        }
        throw new IOException("VDM model path does not exist: " + modelPath);
    }

    private static String toScalarVariableXml(ScalarVariable scalar) {
        String typeXml = switch (scalar.type()) {
            case Real -> "      <Real" + startAttribute(scalar, scalar.initialValue + "") + "/>";
            case Integer -> "      <Integer" + startAttribute(scalar, scalar.initialValue + "") + "/>";
            case Boolean -> "      <Boolean" + startAttribute(scalar, scalar.initialValue + "") + "/>";
            case String -> "      <String" + startAttribute(scalar, scalar.initialValue + "") + "/>";
        };

        String initial = scalar.causality() == Causality.output ? " initial=\"calculated\"" :
                (scalar.causality() == Causality.parameter || scalar.causality() == Causality.calculatedParameter ? " initial=\"exact\"" : "");

        return """
                        <ScalarVariable name="%s" valueReference="%d" causality="%s" variability="%s"%s>
                %s
                        </ScalarVariable>""".formatted(
                escapeXml(Objects.requireNonNullElse(scalar.modelDescriptionName(), scalar.name())),
                scalar.valueReference(),
                scalar.causality(),
                scalar.variability(),
                initial,
                typeXml
        );
    }

    private static String startAttribute(ScalarVariable scalar, String defaultValue) {
        return switch (scalar.causality()) {
            case input, parameter, calculatedParameter -> " start=\"" + escapeXml(defaultValue) + "\" ";
            default -> " ";
        };
    }

    private static String escapeXml(String value) {
        return value
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    private static Path codeLocation() throws IOException {
        try {
            return Paths.get(FmuPacker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (java.net.URISyntaxException e) {
            throw new IOException("Cannot resolve packer location", e);
        }
    }

    private static void copyNativeBinaries(ZipOutputStream zip, String fmuName) throws IOException {
        Path location = codeLocation();
        if (Files.isDirectory(location)) {
            copyDirectoryToZip(zip, location.resolve("unifmu/binaries"), "binaries/",
                    name -> name.replace("unifmu", fmuName));
            return;
        }
        try (ZipFile jar = new ZipFile(location.toFile())) {
            var binaries = jar.stream().filter(entry ->
                    !entry.isDirectory() && entry.getName().startsWith("unifmu/binaries/")).toList();
            if (binaries.isEmpty()) {
                throw new IOException("Packer JAR contains no UniFMU native binaries");
            }
            for (var entry : binaries) {
                try (InputStream input = jar.getInputStream(entry)) {
                    addFile(zip, entry.getName().substring("unifmu/".length()).replace("unifmu", fmuName),
                            input.readAllBytes());
                }
            }
        }
    }

    private static void copyModelResources(ZipOutputStream zip, Path source, String zipPrefix) throws
            IOException {
        if (Files.isDirectory(source)) {
            try (Stream<Path> paths = Files.walk(source)) {
                for (Path path : paths.filter(Files::isRegularFile).toList()) {
                    String entryName = zipPrefix + source.relativize(path).toString().replace('\\', '/');
                    String relative = source.relativize(path).toString().replace('\\', '/');
                    if (Set.of("launch.toml", "log4j2.xml", "backend.jar").contains(relative)
                            || relative.startsWith("classes/") || relative.startsWith("runtime-libs/")) {
                        throw new IOException("Model resource conflicts with a reserved backend path: " + relative);
                    }
                    addFile(zip, entryName, Files.readAllBytes(path));
                }
            }
            return;
        }

        addFile(zip, zipPrefix + source.getFileName(), Files.readAllBytes(source));
    }

    private static void copyDirectoryToZip(ZipOutputStream zip, Path sourceDir, String
            zipPrefix, Function<String, String> renamer) throws IOException {
        try (Stream<Path> paths = Files.walk(sourceDir)) {
            for (Path path : paths.toList()) {
                if (path.equals(sourceDir)) {
                    continue;
                }
                String entryName = zipPrefix + sourceDir.relativize(path).toString().replace('\\', '/');
                if (Files.isDirectory(path)) {
                    addDirectoryEntry(zip, entryName + "/");
                } else {
                    entryName = renamer != null ? renamer.apply(entryName) : entryName;
                    addFile(zip, entryName, Files.readAllBytes(path));
                }
            }
        }
    }

    private static RuntimeArtifact copyRuntimeArtifact(ZipOutputStream zip, String zipPrefix) throws
            IOException {
        Path location = codeLocation();
        if (Files.isRegularFile(location)) {
            addFile(zip, zipPrefix + "backend.jar", Files.readAllBytes(location));
            return new RuntimeArtifact(RuntimeArtifactType.JAR, "backend.jar");
        }
        Path targetDir = location.getParent();

        Path classesDir = location;
        if (!Files.isDirectory(classesDir)) {
            throw new IOException("No runtime artifact found in " + targetDir);
        }
        copyDirectoryToZip(zip, classesDir, zipPrefix + "classes/", null);
        Path dependenciesDir = targetDir.resolve("runtime-libs");
        if (!Files.isDirectory(dependenciesDir)) {
            throw new IOException("Runtime dependencies are missing; build with mvn -pl fmu -am package");
        }
        copyDirectoryToZip(zip, dependenciesDir, zipPrefix + "runtime-libs/", null);
        return new RuntimeArtifact(RuntimeArtifactType.CLASSES, "classes/");
    }

    private static String createLaunchToml(RuntimeArtifact runtimeArtifact, Integer debugPort) {
        List<String> javaArguments = new ArrayList<>();
        javaArguments.add("java");
        if (debugPort != null) {
            javaArguments.add("-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=*:" + debugPort);
        }
        javaArguments.add("-Dlog4j.configurationFile=log4j2.xml");
        javaArguments.add("-Dunifmu.launch.mode=local");
        javaArguments.add("-Dunifmu.fmi.version=fmi2");
        javaArguments.add("-Dunifmu.model.impl=" + MODEL_IMPL_CLASS);
        javaArguments.add("-cp");
        javaArguments.add(runtimeArtifact.path());
        javaArguments.add(MAIN_CLASS);

        return "linux = " + launchCommand(javaArguments, runtimeArtifact, ":") + "\n"
                + "macos = " + launchCommand(javaArguments, runtimeArtifact, ":") + "\n"
                + "windows = " + launchCommand(javaArguments, runtimeArtifact, ";") + "\n";
    }

    private static String launchCommand(List<String> javaArguments, RuntimeArtifact runtimeArtifact,
                                        String classpathSeparator) {
        List<String> arguments = new ArrayList<>(javaArguments);
        if (runtimeArtifact.type() == RuntimeArtifactType.CLASSES) {
            int classpathIndex = arguments.indexOf("-cp") + 1;
            arguments.set(classpathIndex, runtimeArtifact.path() + classpathSeparator + "runtime-libs/*");
        }
        return arguments.stream()
                .map(argument -> "\"" + argument.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(", ", "[", "]"));
    }

    private static void addDirectoryEntry(ZipOutputStream zip, String entryName) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        zip.putNextEntry(entry);
        zip.closeEntry();
    }

    private static void addFile(ZipOutputStream zip, String entryName, byte[] content) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private enum RuntimeArtifactType {
        JAR, CLASSES
    }

    private record RuntimeArtifact(RuntimeArtifactType type, String path) {
    }
}
