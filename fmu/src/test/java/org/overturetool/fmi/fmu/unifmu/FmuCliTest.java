package org.overturetool.fmi.fmu.unifmu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.Arrays;
import java.io.File;
import org.overturetool.fmi.fmu.unifmu.model.VdmRuntimeFmiModel;
import org.overturetool.fmi.fmu.vdmj.FmiCoSimClassInterpreter;
import org.overturetool.fmi.fmu.stdlib.FmuIO;
import com.fujitsu.vdmj.in.definitions.INClassDefinition;
import com.fujitsu.vdmj.runtime.Delegate;
import org.intocps.unifmu.model.fmi2.Fmi2Model.Fmi2Status;
import com.fujitsu.vdmj.Settings;
import com.fujitsu.vdmj.config.Properties;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;

import static org.junit.jupiter.api.Assertions.*;

class FmuCliTest {
    @TempDir
    Path temporary;
    private final StringWriter output = new StringWriter();

    private int execute(String... args) {
        return new CommandLine(new FmuCli())
                .setOut(new PrintWriter(output, true))
                .setErr(new PrintWriter(output, true)).execute(args);
    }

    @Test
    void helpHighlightsStartingAndPackingNotDebugging() {
        assertEquals(0, execute("--help"));
        assertTrue(output.toString().contains("init"));
        assertTrue(output.toString().contains("pack"));
        assertTrue(output.toString().contains("update"));
        output.getBuffer().setLength(0);
        assertEquals(0, execute("pack", "--help"));
        assertTrue(output.toString().contains("--output"));
        assertTrue(output.toString().contains("Developer option"));
    }

    @Test
    void createsAndPacksAllTypesAndPreservesModelResources() throws Exception {
        Path project = temporary.resolve("starter");
        assertEquals(0, execute("init", project.toString()), output.toString());
        for (String file : List.of(".vdmfmu", ".gitignore", "pack.sh", "pack.cmd", "test.sh", "test.cmd", "model/System.vdmrt",
                "model/World.vdmrt", "model/HardwareInterface.vdmrt", "model/lib/Fmi.vdmrt")) {
            assertTrue(Files.isRegularFile(project.resolve(file)), file);
        }
        assertFalse(Files.exists(project.resolve("model/lib/IO.vdmrt")));
        assertEquals("/dist/\n", Files.readString(project.resolve(".gitignore")));
        String exporter = Path.of(FmuPacker.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .toAbsolutePath().normalize().toString();
        assertTrue(Files.readString(project.resolve("pack.sh"))
                .contains("JAR='" + exporter.replace("'", "'\"'\"'") + "'"));
        assertTrue(Files.readString(project.resolve("pack.cmd"))
                .contains("set \"FMU_JAR=" + exporter.replace("%", "%%") + "\""));
        assertFalse(Files.readString(project.resolve("pack.sh")).contains("@FMU_JAR@"));
        assertFalse(Files.readString(project.resolve("pack.cmd")).contains("@FMU_JAR@"));
        Files.createDirectories(project.resolve("model/data"));
        Files.writeString(project.resolve("model/data/config.json"), "{\"gain\":2}");
        Files.writeString(project.resolve("model/data/helper.sh"), "user model resource");
        assertEquals(0, execute("pack", project.toString()), output.toString());
        try (ZipFile zip = new ZipFile(project.resolve("dist/starter.fmu").toFile())) {
            assertNotNull(zip.getEntry("resources/data/config.json"));
            assertNotNull(zip.getEntry("resources/data/helper.sh"));
            assertNull(zip.getEntry("resources/pack.sh"));
            assertNull(zip.getEntry("resources/pack.cmd"));
            assertNull(zip.getEntry("resources/test.sh"));
            assertNull(zip.getEntry("resources/test.cmd"));
            assertNull(zip.getEntry("resources/.vdmfmu"));
            String xml = new String(zip.getInputStream(zip.getEntry("modelDescription.xml")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            for (String type : List.of("Real", "Integer", "Boolean", "String")) {
                assertTrue(xml.contains("<" + type), xml);
            }
            assertTrue(xml.contains("name=\"vdm.settings.prechecks\""));
            assertTrue(xml.contains("name=\"vdm.properties.in_typebind_limit\""));
            assertTrue(xml.contains("name=\"vdm.rt_log_prefix\""));
            assertTrue(xml.contains("name=\"vdm.io_base_directory\""));
        }
    }

    @Test
    void updatesScriptsAndLibrariesWithoutOverwritingUserModels() throws Exception {
        Path project = temporary.resolve("with-libraries");
        assertEquals(0, execute("init", project.toString(), "--with-stdlib"), output.toString());
        for (String library : List.of("IO", "CSV", "MATH", "VDMUtil", "VDMUnit")) {
            assertTrue(Files.size(project.resolve("model/lib/" + library + ".vdmrt")) > 0);
        }
        assertEquals(0, execute("pack", project.toString()), output.toString());
        Files.writeString(project.resolve("model/HardwareInterface.vdmrt"), "user model");
        Files.writeString(project.resolve("model/lib/IO.vdmrt"), "edited library");
        Files.writeString(project.resolve("pack.sh"), "old script");
        Files.writeString(project.resolve("test.sh"), "old test script");
        Files.delete(project.resolve("model/lib/CSV.vdmrt"));
        assertEquals(0, execute("update", project.toString(), "--with-stdlib"), output.toString());
        assertEquals("user model", Files.readString(project.resolve("model/HardwareInterface.vdmrt")));
        assertEquals("edited library", Files.readString(project.resolve("model/lib/IO.vdmrt")));
        assertTrue(Files.readString(project.resolve("pack.sh")).startsWith("#!/bin/sh"));
        assertTrue(Files.readString(project.resolve("test.sh")).contains("fmpy"));
        assertTrue(Files.isRegularFile(project.resolve("model/lib/CSV.vdmrt")));
        assertEquals(0, execute("update", project.toString(), "--with-stdlib", "--overwrite-libraries"));
        assertNotEquals("edited library", Files.readString(project.resolve("model/lib/IO.vdmrt")));
        assertEquals("user model", Files.readString(project.resolve("model/HardwareInterface.vdmrt")));
    }

    @Test
    void rejectsOverwriteInvalidProjectsAndInvalidPackingOptions() throws Exception {
        Path project = temporary.resolve("existing");
        assertEquals(0, execute("init", project.toString()));
        assertNotEquals(0, execute("init", project.toString()));
        assertNotEquals(0, execute("update", temporary.toString()));
        assertNotEquals(0, execute("update", project.toString(), "--overwrite-libraries"));
        assertNotEquals(0, execute("pack", project.toString(), "--debug=0"));
        assertNotEquals(0, execute("pack", project.toString(), "--name", "../escape"));
        assertNotEquals(0, execute("pack", project.toString(), "--output", project.resolve("model/out").toString()));
        assertFalse(Files.exists(project.resolve("model/out")));
        assertNotEquals(0, execute("pack", project.toString(), "--unknown-option"));
    }

    @Test
    void preservesResourceCollisionsByFailingAndReportsInvalidSpecifications() throws Exception {
        Path project = temporary.resolve("invalid");
        assertEquals(0, execute("init", project.toString()));
        Files.writeString(project.resolve("model/launch.toml"), "user data");
        Files.writeString(project.resolve("dist/invalid.fmu"), "previous FMU");
        assertNotEquals(0, execute("pack", project.toString()));
        assertTrue(output.toString().contains("reserved backend path"));
        assertEquals("previous FMU", Files.readString(project.resolve("dist/invalid.fmu")));
        Files.delete(project.resolve("model/launch.toml"));
        Files.writeString(project.resolve("model/Controller.vdmrt"), "not valid VDM");
        assertNotEquals(0, execute("pack", project.toString()));
    }

    @Test
    void supportsNamedOutputAndDeveloperDebugOption() throws Exception {
        Path project = temporary.resolve("debug-project");
        assertEquals(0, execute("init", project.toString()));
        assertEquals(0, execute("pack", project.toString(), "-n", "custom", "-o",
                temporary.resolve("output").toString(), "--debug"), output.toString());
        assertTrue(output.toString().contains("publish it with -p 5005:5005"));
        try (ZipFile zip = new ZipFile(temporary.resolve("output/custom.fmu").toFile())) {
            String launch = new String(zip.getInputStream(zip.getEntry("resources/launch.toml")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(launch.contains("suspend=y,address=*:5005"));
        }
    }

    @Test
    void starterSimulatesEveryPortType() throws Exception {
        Path project = temporary.resolve("simulation");
        assertEquals(0, execute("init", project.toString()));
        List<Path> specifications;
        try (var files = Files.walk(project.resolve("model"))) {
            specifications = files.filter(path -> path.toString().endsWith(".vdmrt")).sorted().toList();
        }
        var variables = FmuPacker.getScalarVariables(specifications);
        var references = variables.stream().collect(java.util.stream.Collectors.toMap(
                FmuPacker.ScalarVariable::name, FmuPacker.ScalarVariable::valueReference));
        var model = new VdmRuntimeFmiModel("starter", project.resolve("model").toUri(), false, false);
        assertEquals(Fmi2Status.OK, model.fmi2SetupExperiment(0, 3.0, null));
        assertEquals(Fmi2Status.OK, model.fmi2SetReal(List.of(references.get("System.hwi.realInput")), List.of(1.5)));
        assertEquals(Fmi2Status.OK, model.fmi2SetInteger(List.of(references.get("System.hwi.integerInput")), List.of(7)));
        assertEquals(Fmi2Status.OK, model.fmi2SetBoolean(List.of(references.get("System.hwi.booleanInput")), List.of(true)));
        assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(references.get("System.hwi.stringInput")), List.of("test")));
        assertEquals(List.of(0), model.fmi2GetInteger(List.of(references.get("System.hwi.integerOutput"))).values);
        assertEquals(List.of(""), model.fmi2GetString(List.of(references.get("System.hwi.stringOutput"))).values);
        assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
        assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
        assertEquals(Fmi2Status.OK, model.fmi2DoStep(0, 0.5, false));
        double first = model.fmi2GetReal(List.of(references.get("System.hwi.realOutput"))).values.getFirst();
        assertTrue(first > 1.9 && first < 2.1, "Triangle at 0.5 s: " + first);
        assertEquals(List.of(7), model.fmi2GetInteger(List.of(references.get("System.hwi.integerOutput"))).values);
        assertEquals(List.of(true), model.fmi2GetBoolean(List.of(references.get("System.hwi.booleanOutput"))).values);
        assertEquals(List.of("test low"), model.fmi2GetString(List.of(references.get("System.hwi.stringOutput"))).values);
        assertEquals(Fmi2Status.OK, model.fmi2DoStep(0.5, 1, false));
        double second = model.fmi2GetReal(List.of(references.get("System.hwi.realOutput"))).values.getFirst();
        assertTrue(second > 2.9 && second < 3.1, "Triangle at 1.5 s: " + second);
        assertEquals(List.of(8), model.fmi2GetInteger(List.of(references.get("System.hwi.integerOutput"))).values);
        assertEquals(List.of(false), model.fmi2GetBoolean(List.of(references.get("System.hwi.booleanOutput"))).values);
        assertEquals(List.of("test high"), model.fmi2GetString(List.of(references.get("System.hwi.stringOutput"))).values);
        assertEquals(Fmi2Status.OK, model.fmi2DoStep(1.5, 1, false));
        double third = model.fmi2GetReal(List.of(references.get("System.hwi.realOutput"))).values.getFirst();
        assertTrue(third > 2.9 && third < 3.1, "Triangle at 2.5 s: " + third);
        assertEquals(List.of(9), model.fmi2GetInteger(List.of(references.get("System.hwi.integerOutput"))).values);
        assertEquals(List.of(true), model.fmi2GetBoolean(List.of(references.get("System.hwi.booleanOutput"))).values);
        assertEquals(List.of("test low"), model.fmi2GetString(List.of(references.get("System.hwi.stringOutput"))).values);
    }

    @Test
    void rewiresIoAndCsvDelegatesBeforeSystemInitialization() throws Exception {
        Path project = temporary.resolve("delegates");
        assertEquals(0, execute("init", project.toString(), "--with-stdlib"), output.toString());
        Path base = Files.createDirectory(temporary.resolve("io-base"));
        Path ioFile = base.resolve("io-output.txt");
        Path csvFile = base.resolve("csv-output.txt");
        Path absoluteFile = temporary.resolve("absolute-output.txt");
        Path system = project.resolve("model/System.vdmrt");
        String original = Files.readString(system);
        String constructor = "System() == cpu.deploy(controller);";
        assertTrue(original.contains(constructor));
        String absolutePath = absoluteFile.toString().replace("\\", "\\\\").replace("\"", "\\\"");
        Files.writeString(system, original.replace(constructor, """
                System() ==
                (
                    dcl ioResult : bool := IO`fwriteval[int]("io-output.txt", 42, <start>);
                    dcl csvResult : bool := CSV`fwriteval("csv-output.txt", [1, 2], <start>);
                    dcl writer : IO := new IO();
                    dcl echoResult : bool := writer.fecho("%s", "absolute", <start>);
                    dcl ioRead : bool * [int] := IO`freadval[int]("io-output.txt");
                    dcl csvRead : bool * [seq of int] := CSV`freadval[seq of int]("csv-output.txt", 1);
                    dcl csvLines : bool * [nat] := CSV`flinecount("csv-output.txt");
                    hwi.booleanOutput.setValue(ioResult and csvResult and echoResult and
                        ioRead = mk_(true, 42) and csvRead = mk_(true, [1, 2]) and csvLines = mk_(true, 1));
                    cpu.deploy(controller)
                );""".formatted(absolutePath)));

        var model = new VdmRuntimeFmiModel("delegates", project.resolve("model").toUri(), false, false);
        try {
            assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
            assertEquals(Fmi2Status.OK, model.fmi2SetString(
                    List.of(VdmSettings.IO_BASE_DIRECTORY_REFERENCE), List.of(base.toString())));
            assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
            assertEquals("42", Files.readString(ioFile));
            assertEquals("1,2", Files.readString(csvFile).strip());
            assertEquals("absolute", Files.readString(absoluteFile));
            var references = FmuPacker.getScalarVariables(modelFiles(project)).stream().collect(Collectors.toMap(
                    FmuPacker.ScalarVariable::name, FmuPacker.ScalarVariable::valueReference));
            assertEquals(List.of(true), model.fmi2GetBoolean(List.of(references.get("System.hwi.booleanOutput"))).values);

            var interpreterField = VdmRuntimeFmiModel.class.getDeclaredField("interpreter");
            interpreterField.setAccessible(true);
            var interpreter = (FmiCoSimClassInterpreter) interpreterField.get(model);
            var delegateField = INClassDefinition.class.getDeclaredField("delegate");
            delegateField.setAccessible(true);
            var nameField = Delegate.class.getDeclaredField("name");
            nameField.setAccessible(true);
            var checkedNames = new java.util.HashSet<String>();
            for (var definition : interpreter.getClasses()) {
                String name = definition.name.getName();
                if (List.of("IO", "CSV", "MATH").contains(name)) {
                    Object delegate = delegateField.get(definition);
                    assertEquals(name.equals("MATH") ? name : FmuIO.class.getPackageName() + ".Fmu" + name,
                            nameField.get(delegate));
                    checkedNames.add(name);
                }
            }
            assertEquals(java.util.Set.of("IO", "CSV", "MATH"), checkedNames);
        } finally {
            assertEquals(Fmi2Status.OK, model.fmi2Terminate());
        }
    }

    @Test
    void leavesStandardDelegatesWhenIoBaseDirectoryIsEmpty() throws Exception {
        Path project = temporary.resolve("standard-delegates");
        assertEquals(0, execute("init", project.toString(), "--with-stdlib"), output.toString());
        var model = new VdmRuntimeFmiModel("standard-delegates", project.resolve("model").toUri(), false, false);
        try {
            assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
            assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
            var interpreterField = VdmRuntimeFmiModel.class.getDeclaredField("interpreter");
            interpreterField.setAccessible(true);
            var interpreter = (FmiCoSimClassInterpreter) interpreterField.get(model);
            var delegateField = INClassDefinition.class.getDeclaredField("delegate");
            delegateField.setAccessible(true);
            var nameField = Delegate.class.getDeclaredField("name");
            nameField.setAccessible(true);
            var checkedNames = new java.util.HashSet<String>();
            for (var definition : interpreter.getClasses()) {
                String name = definition.name.getName();
                if (List.of("IO", "CSV").contains(name)) {
                    assertEquals(name, nameField.get(delegateField.get(definition)));
                    checkedNames.add(name);
                }
            }
            assertEquals(java.util.Set.of("IO", "CSV"), checkedNames);
        } finally {
            assertEquals(Fmi2Status.OK, model.fmi2Terminate());
        }
    }

    @Test
    void ioAndCsvReadsPreferExistingRelativeFilesOverWrittenCopies() throws Exception {
        Path project = temporary.resolve("read-precedence");
        assertEquals(0, execute("init", project.toString(), "--with-stdlib"), output.toString());
        Path base = Files.createDirectory(temporary.resolve("read-base"));
        Files.createDirectory(base.resolve("target"));
        Path sourceIo = Files.createTempFile(Path.of("target"), "vdm-io-", ".txt");
        Path sourceCsv = Files.createTempFile(Path.of("target"), "vdm-csv-", ".csv");
        try {
            Files.writeString(sourceIo, "42");
            Files.writeString(sourceCsv, "1,2\n3,4\n");
            String ioPath = sourceIo.toString().replace("\\", "\\\\");
            String csvPath = sourceCsv.toString().replace("\\", "\\\\");
            Path system = project.resolve("model/System.vdmrt");
            String original = Files.readString(system);
            String constructor = "System() == cpu.deploy(controller);";
            assertTrue(original.contains(constructor));
            Files.writeString(system, original.replace(constructor, """
                    System() ==
                    (
                        dcl ioWrite : bool := IO`fwriteval[int]("%s", 99, <start>);
                        dcl csvWrite : bool := CSV`fwriteval("%s", [9], <start>);
                        dcl ioRead : bool * [int] := IO`freadval[int]("%s");
                        dcl csvRead : bool * [seq of int] := CSV`freadval[seq of int]("%s", 1);
                        dcl csvLines : bool * [nat] := CSV`flinecount("%s");
                        hwi.booleanOutput.setValue(ioWrite and csvWrite and ioRead = mk_(true, 42)
                            and csvRead = mk_(true, [1, 2]) and csvLines = mk_(true, 2));
                        cpu.deploy(controller)
                    );""".formatted(ioPath, csvPath, ioPath, csvPath, csvPath)));

            var model = new VdmRuntimeFmiModel("read-precedence", project.resolve("model").toUri(), false, false);
            try {
                assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
                assertEquals(Fmi2Status.OK, model.fmi2SetString(
                        List.of(VdmSettings.IO_BASE_DIRECTORY_REFERENCE), List.of(base.toString())));
                assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
                var references = FmuPacker.getScalarVariables(modelFiles(project)).stream().collect(Collectors.toMap(
                        FmuPacker.ScalarVariable::name, FmuPacker.ScalarVariable::valueReference));
                assertEquals(List.of(true), model.fmi2GetBoolean(List.of(references.get("System.hwi.booleanOutput"))).values);
                assertEquals("99", Files.readString(base.resolve(sourceIo)));
                assertEquals("9", Files.readString(base.resolve(sourceCsv)).strip());
                assertEquals("42", Files.readString(sourceIo));
                assertEquals("1,2\n3,4\n", Files.readString(sourceCsv));
            } finally {
                assertEquals(Fmi2Status.OK, model.fmi2Terminate());
            }
        } finally {
            Files.deleteIfExists(sourceIo);
            Files.deleteIfExists(sourceCsv);
        }
    }

    private List<Path> modelFiles(Path project) throws Exception {
        try (var files = Files.walk(project.resolve("model"))) {
            return files.filter(path -> path.toString().endsWith(".vdmrt")).sorted().toList();
        }
    }

    @Test
    void initializedOutputsReflectConstructorInputsBeforeFirstStep() throws Exception {
        Path project = temporary.resolve("initial-outputs");
        assertEquals(0, execute("init", project.toString()));
        Path system = project.resolve("model/System.vdmrt");
        String original = Files.readString(system);
        String constructor = "System() == cpu.deploy(controller);";
        assertTrue(original.contains(constructor));
        Files.writeString(system, original.replace(constructor, """
                System() ==
                (
                    hwi.realOutput.setValue(hwi.realInput.getValue());
                    hwi.integerOutput.setValue(hwi.integerInput.getValue());
                    hwi.booleanOutput.setValue(hwi.booleanInput.getValue());
                    hwi.stringOutput.setValue(hwi.stringInput.getValue());
                    cpu.deploy(controller)
                );"""));

        List<Path> specifications;
        try (var files = Files.walk(project.resolve("model"))) {
            specifications = files.filter(path -> path.toString().endsWith(".vdmrt")).sorted().toList();
        }
        var references = FmuPacker.getScalarVariables(specifications).stream().collect(Collectors.toMap(
                FmuPacker.ScalarVariable::name, FmuPacker.ScalarVariable::valueReference));
        var model = new VdmRuntimeFmiModel("initial-outputs", project.resolve("model").toUri(), false, false);
        try {
            assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
            assertEquals(Fmi2Status.OK, model.fmi2SetReal(List.of(references.get("System.hwi.realInput")), List.of(1.5)));
            assertEquals(Fmi2Status.OK, model.fmi2SetInteger(List.of(references.get("System.hwi.integerInput")), List.of(7)));
            assertEquals(Fmi2Status.OK, model.fmi2SetBoolean(List.of(references.get("System.hwi.booleanInput")), List.of(true)));
            assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(references.get("System.hwi.stringInput")), List.of("test")));
            assertEquals(List.of(0.0), model.fmi2GetReal(List.of(references.get("System.hwi.realOutput"))).values);
            assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
            assertEquals(List.of(1.5), model.fmi2GetReal(List.of(references.get("System.hwi.realOutput"))).values);
            assertEquals(List.of(7), model.fmi2GetInteger(List.of(references.get("System.hwi.integerOutput"))).values);
            assertEquals(List.of(true), model.fmi2GetBoolean(List.of(references.get("System.hwi.booleanOutput"))).values);
            assertEquals(List.of("test"), model.fmi2GetString(List.of(references.get("System.hwi.stringOutput"))).values);
        } finally {
            assertEquals(Fmi2Status.OK, model.fmi2Terminate());
        }
    }

    @Test
    void settingsAreFixedParametersAndRtLogUsesInstanceName() throws Exception {
        Path project = temporary.resolve("settings");
        assertEquals(0, execute("init", project.toString()));
        List<Path> specifications;
        try (var files = Files.walk(project.resolve("model"))) {
            specifications = files.filter(path -> path.toString().endsWith(".vdmrt")).sorted().toList();
        }
        var variables = FmuPacker.getScalarVariables(specifications);
        var references = variables.stream().collect(Collectors.toMap(
                FmuPacker.ScalarVariable::name, FmuPacker.ScalarVariable::valueReference));
        assertTrue(variables.stream().filter(v -> v.definition() != null)
                .allMatch(v -> v.valueReference() >= VdmSettings.MODEL_REFERENCE_START));
        String xml = FmuPacker.createModelDescription("settings", variables);
        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new java.io.StringReader(xml)));
        var xmlVariables = document.getElementsByTagName("ScalarVariable");
        for (VdmSettings.Parameter parameter : VdmSettings.parameters()) {
            var variable = (org.w3c.dom.Element) xmlVariables.item(parameter.reference());
            assertEquals(parameter.name(), variable.getAttribute("name"));
            assertEquals(Integer.toString(parameter.reference()), variable.getAttribute("valueReference"));
            assertEquals("parameter", variable.getAttribute("causality"));
            assertEquals("fixed", variable.getAttribute("variability"));
            var type = (org.w3c.dom.Element) variable.getElementsByTagName(parameter.type().name()).item(0);
            assertNotNull(type);
            assertEquals(parameter.defaultValue().toString(), type.getAttribute("start"));
            if (parameter.reference() != VdmSettings.RT_LOG_PREFIX_REFERENCE
                    && parameter.reference() != VdmSettings.IO_BASE_DIRECTORY_REFERENCE) {
                boolean setting = parameter.name().startsWith("vdm.settings.");
                String fieldName = parameter.name().substring(parameter.name().lastIndexOf('.') + 1);
                Object vdmDefault = (setting ? Settings.class : Properties.class).getField(fieldName).get(null);
                if (vdmDefault == null) {
                    vdmDefault = "";
                } else if (vdmDefault instanceof Long number) {
                    vdmDefault = Math.toIntExact(number);
                }
                assertEquals(vdmDefault, parameter.defaultValue(), parameter.name());
            }
        }
        var unknowns = document.getElementsByTagName("Unknown");
        assertEquals(variables.stream().filter(v -> v.causality() == FmuPacker.Causality.output).count(),
                unknowns.getLength());
        for (int i = 0; i < unknowns.getLength(); i++) {
            int index = Integer.parseInt(((org.w3c.dom.Element) unknowns.item(i)).getAttribute("index"));
            assertEquals("output", ((org.w3c.dom.Element) xmlVariables.item(index - 1)).getAttribute("causality"));
        }

        var model = new VdmRuntimeFmiModel("instance one", project.resolve("model").toUri(), false, false);
        int prechecks = references.get("vdm.settings.prechecks");
        int timeslice = references.get("vdm.properties.scheduler_virtual_timeslice");
        int limit = references.get("vdm.properties.in_typebind_limit");
        int logPrefix = references.get("vdm.rt_log_prefix");
        int debugClass = references.get("vdm.properties.debug_link_class");
        int gain = references.get("HardwareInterface.gain");
        try {
            assertEquals(List.of(true), model.fmi2GetBoolean(List.of(prechecks)).values);
            assertEquals(List.of(10000), model.fmi2GetInteger(List.of(timeslice)).values);
            assertEquals(List.of(""), model.fmi2GetString(List.of(debugClass)).values);
            assertEquals(Fmi2Status.Error, model.fmi2SetInteger(List.of(prechecks), List.of(1)));
            assertEquals(Fmi2Status.Error, model.fmi2SetBoolean(List.of(99, prechecks), List.of(true, false)));
            assertEquals(Fmi2Status.OK, model.fmi2SetInteger(List.of(timeslice, limit), List.of(12000, 150000)));
            assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(logPrefix), List.of(temporary.toString())));
            assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(debugClass), List.of("test.Class")));
            assertEquals(List.of("test.Class"), model.fmi2GetString(List.of(debugClass)).values);
            assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(debugClass), List.of("")));
            assertEquals(Fmi2Status.OK, model.fmi2SetReal(List.of(gain), List.of(3.0)));
            assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
            assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
            assertFalse(Settings.prechecks);
            assertEquals(12000, Properties.scheduler_virtual_timeslice);
            assertEquals(150000L, Properties.in_typebind_limit);
            assertNull(Properties.debug_link_class);
            assertEquals(Fmi2Status.Error, model.fmi2SetBoolean(List.of(prechecks), List.of(true)));
            assertEquals(Fmi2Status.Error, model.fmi2SetInteger(List.of(timeslice), List.of(10)));
            assertEquals(Fmi2Status.Error, model.fmi2SetString(List.of(logPrefix), List.of("other")));
            assertEquals(Fmi2Status.Error, model.fmi2ExitInitializationMode());
            assertEquals(List.of(false), model.fmi2GetBoolean(List.of(prechecks)).values);
            assertEquals(Fmi2Status.OK, model.fmi2DoStep(0, 0.5, false));
            double outputValue = model.fmi2GetReal(List.of(references.get("System.hwi.realOutput"))).values.getFirst();
            assertTrue(outputValue > 0.70 && outputValue < 0.80, "Expected gain override to survive reparse: " + outputValue);
        } finally {
            try {
                assertEquals(Fmi2Status.OK, model.fmi2Terminate());
            } finally {
                VdmSettings.apply(VdmSettings.defaults());
            }
        }
        Path log = temporary.resolve("instance+one.logrt");
        assertTrue(Files.isRegularFile(log));
        assertTrue(Files.size(log) > 0);
        Path html = temporary.resolve("instance+one.logrt.html");
        assertTrue(Files.isRegularFile(html));
        assertTrue(Files.readString(html).contains(java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(log))));
    }

    @Test
    void rtLogDirectoryAcceptsTrailingSeparator() throws Exception {
        Path project = temporary.resolve("trailing-separator");
        assertEquals(0, execute("init", project.toString()));
        var model = new VdmRuntimeFmiModel("instance", project.resolve("model").toUri(), false, false);
        try {
            assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(VdmSettings.RT_LOG_PREFIX_REFERENCE),
                    List.of(temporary.toString() + File.separator)));
            assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
            assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
        } finally {
            assertEquals(Fmi2Status.OK, model.fmi2Terminate());
        }
        assertTrue(Files.isRegularFile(temporary.resolve("instance.logrt")));
        assertTrue(Files.isRegularFile(temporary.resolve("instance.logrt.html")));
    }

    @Test
    void createsStandaloneVisualizationForExistingLog() throws Exception {
        Path log = temporary.resolve("existing trace.logrt");
        String trace = "CPUdecl -> id: 1 name: \"</script><script>alert(1)</script>\" time: 0\n"
                + "DelayedThreadSwapIn -> id: 2 cpunm: 1 delay: 90000000 time: 100000000\n";
        Files.writeString(log, trace);
        assertEquals(0, execute("view-rtlog", log.toString()));
        String html = Files.readString(temporary.resolve("existing trace.logrt.html"));
        assertTrue(html.contains(java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(log))));
        assertFalse(html.contains(trace));
        assertTrue(html.contains("Execution overview"));
        assertTrue(html.contains("CPU detail"));
        assertTrue(html.contains("delayed swap in"));
        assertTrue(html.contains("operation requested / activated / completed"));
        assertTrue(html.contains("Find first delayed swap-in"));
    }

    @Test
    void missingRtLogFailsVisualization() {
        assertThrows(java.io.IOException.class, () -> RtLogHtml.generate(temporary.resolve("missing.logrt")));
        assertFalse(Files.exists(temporary.resolve("missing.logrt.html")));
    }

    @Test
    void reportsVisualizationFailureOnTermination() throws Exception {
        Path project = temporary.resolve("report-error");
        assertEquals(0, execute("init", project.toString()));
        Files.createDirectory(temporary.resolve("instance.logrt.html"));
        var model = new VdmRuntimeFmiModel("instance", project.resolve("model").toUri(), false, false);
        assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(VdmSettings.RT_LOG_PREFIX_REFERENCE),
                List.of(temporary.toString())));
        assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
        assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
        assertEquals(Fmi2Status.Error, model.fmi2Terminate());
        assertTrue(Files.isRegularFile(temporary.resolve("instance.logrt")));
    }

    @Test
    void inaccessibleRtLogDirectoryFailsInitialization() throws Exception {
        Path project = temporary.resolve("bad-log");
        assertEquals(0, execute("init", project.toString()));
        var model = new VdmRuntimeFmiModel("instance", project.resolve("model").toUri(), false, false);
        assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(VdmSettings.RT_LOG_PREFIX_REFERENCE),
                List.of(temporary.resolve("missing").toString())));
        assertEquals(Fmi2Status.OK, model.fmi2EnterInitializationMode());
        assertEquals(Fmi2Status.Error, model.fmi2ExitInitializationMode());
        assertEquals(Fmi2Status.OK, model.fmi2SetString(List.of(VdmSettings.RT_LOG_PREFIX_REFERENCE), List.of("")));
        assertEquals(Fmi2Status.OK, model.fmi2ExitInitializationMode());
        assertEquals(Fmi2Status.OK, model.fmi2Terminate());
    }

    @Test
    void generatedPlatformHelperRunsFromAnotherDirectoryWithSpacesInPaths() throws Exception {
        Path project = temporary.resolve("project with spaces");
        assertEquals(0, execute("init", project.toString()));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, FmuPacker.class.getName());
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(path -> Path.of(path).toAbsolutePath().toUri().toASCIIString())
                .collect(Collectors.joining(" "));
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classpath);
        Path launcher = temporary.resolve("test launcher.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(launcher), manifest)) {
            jar.flush();
        }
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        ProcessBuilder builder = windows
                ? new ProcessBuilder("cmd.exe", "/d", "/c", "call", project.resolve("pack.cmd").toString(),
                        launcher.toString(), "--name", "helper-test")
                : new ProcessBuilder("sh", project.resolve("pack.sh").toString(),
                        launcher.toString(), "--name", "helper-test");
        Path log = temporary.resolve("helper.log");
        Process process = builder.directory(temporary.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        assertTrue(finished, "Packing helper timed out");
        assertEquals(0, process.exitValue(), Files.readString(log));
        assertTrue(Files.isRegularFile(project.resolve("dist/helper-test.fmu")), Files.readString(log));
    }

    @Test
    void testHelpersUseDefaultProjectFmuName() throws Exception {
        Path project = temporary.resolve("project-parent with spaces").resolve("controller");
        assertEquals(0, execute("init", project.toString()));
        String shell = Files.readString(project.resolve("test.sh"));
        String windows = Files.readString(project.resolve("test.cmd"));
        assertFalse(shell.contains("--name test-model"));
        assertFalse(windows.contains("--name test-model"));
        assertTrue(shell.contains("$PROJECT_DIR/dist/$PROJECT_NAME.fmu"));
        assertTrue(windows.contains("dist\\%PROJECT_NAME%.fmu"));
    }

    @Test
    void shellTestHelperRefreshesAndSimulatesDefaultFmu() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path project = temporary.resolve("parent with spaces").resolve("controller");
        assertEquals(0, execute("init", project.toString()));
        assertEquals(0, execute("pack", project.toString()));
        Path fmu = project.resolve("dist/controller.fmu");
        assertTrue(Files.isRegularFile(fmu));
        Files.writeString(fmu, "stale");

        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, FmuPacker.class.getName());
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH,
                Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                        .map(path -> Path.of(path).toAbsolutePath().toUri().toASCIIString())
                        .collect(Collectors.joining(" ")));
        Path launcher = temporary.resolve("test launcher.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(launcher), manifest)) {
            jar.flush();
        }

        Path python = project.resolve("dist/.fmpy-venv/bin/python");
        Files.createDirectories(python.getParent());
        Files.writeString(python, "#!/bin/sh\nprintf '%s\\n' \"$@\" >> \"$FMPY_CAPTURE\"\n");
        assertTrue(python.toFile().setExecutable(true));
        Path capture = temporary.resolve("fmpy-arguments.txt");
        Path log = temporary.resolve("test-helper.log");
        ProcessBuilder builder = new ProcessBuilder("sh", project.resolve("test.sh").toString(), launcher.toString())
                .directory(temporary.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("FMPY_CAPTURE", capture.toString());
        Process process = builder.start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        assertTrue(finished, "Test helper timed out");
        assertEquals(0, process.exitValue(), Files.readString(log));
        try (ZipFile archive = new ZipFile(fmu.toFile())) {
            assertNotNull(archive.getEntry("modelDescription.xml"));
        }
        assertFalse(Files.exists(project.resolve("dist/test-model.fmu")));
        assertEquals(List.of("-m", "pip", "install", "fmpy[complete]", "-m", "fmpy", "simulate",
                fmu.toString(), "--stop-time", "8", "--show-plot"), Files.readAllLines(capture));
    }
}
