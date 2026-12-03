package org.overturetool.fmi.fmu.unifmu;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.overturetool.fmi.fmu.unifmu.model.VdmFmiModel;
import org.intocps.unifmu.model.fmi2.Fmi2Model.Fmi2Status;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.zip.ZipFile;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public class FmuPackerTest {

    @TempDir
    Path tempDir;

    @Test
    void scalarVariableNameOverridesOnlyModelDescriptionName() throws Exception {
        Path sourceDir = Paths.get("src", "test", "resources", "model");
        try (var sourceFiles = Files.walk(sourceDir)) {
            for (Path source : sourceFiles.toList()) {
                Path destination = tempDir.resolve(sourceDir.relativize(source));
                if (Files.isDirectory(source)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(source, destination);
                }
            }
        }

        Path hardwareInterface = tempDir.resolve("HardwareInterface.vdmrt");
        String source = Files.readString(hardwareInterface, StandardCharsets.UTF_8);
        String updated = source.replace(
                "@ScalarVariable(  <input>,<continuous>)",
                "@ScalarVariable(\"custom-level\", <input>, <continuous>)");
        Assertions.assertNotEquals(source, updated, "Expected to update the level annotation");
        String updatedWithNilName = updated.replace(
                "@ScalarVariable(  <output>,<discrete>)",
                "@ScalarVariable(nil, <output>, <discrete>)");
        Assertions.assertNotEquals(updated, updatedWithNilName, "Expected to update the output annotation");
        Files.writeString(hardwareInterface, updatedWithNilName, StandardCharsets.UTF_8);

        List<Path> modelFiles;
        try (var files = Files.walk(tempDir)) {
            modelFiles = files.filter(path -> path.toString().endsWith(".vdmrt")).toList();
        }
        var scalars = FmuPacker.getScalarVariables(modelFiles);
        var customNamedScalar = scalars.stream()
                .filter(scalar -> scalar.name().equals("System.hwi.level"))
                .findFirst()
                .orElseThrow();
        var defaultNamedScalar = scalars.stream()
                .filter(scalar -> scalar.name().equals("System.hwi.valveState"))
                .findFirst()
                .orElseThrow();
        var legacyNamedScalar = scalars.stream()
                .filter(scalar -> scalar.name().equals("HardwareInterface.minlevel"))
                .findFirst()
                .orElseThrow();

        Assertions.assertEquals("custom-level", customNamedScalar.modelDescriptionName());
        Assertions.assertEquals(FmuPacker.Causality.input, customNamedScalar.causality());
        Assertions.assertEquals(FmuPacker.Variability.continuous, customNamedScalar.variability());
        Assertions.assertEquals("System.hwi.level", customNamedScalar.name());
        Assertions.assertNull(defaultNamedScalar.modelDescriptionName());
        Assertions.assertNull(legacyNamedScalar.modelDescriptionName());
        String modelDescription = FmuPacker.createModelDescription("model", scalars);
        Assertions.assertTrue(modelDescription.contains("<ScalarVariable name=\"custom-level\""));
        Assertions.assertTrue(modelDescription.contains("<ScalarVariable name=\"System.hwi.valveState\""));
        Assertions.assertTrue(modelDescription.contains("<ScalarVariable name=\"HardwareInterface.minlevel\""));
    }

    @Test
    void packsFromRepositoryRootWithRootTargetDirectory() throws Exception {
        Path module = Paths.get("").toAbsolutePath();
        Path repository = module.getParent();
        Path output = repository.resolve("target/FmuPackerTest/root-working-directory");
        Files.createDirectories(output);
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(path -> module.resolve(path).normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));
        Path log = output.resolve("packer.log");
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-cp", classpath, FmuPacker.class.getName(),
                module.resolve("src/test/resources/model").toString(), output.toString(), "root-model")
                .directory(repository.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        Assertions.assertTrue(finished, "Packer did not finish");
        Assertions.assertEquals(0, process.exitValue(), Files.readString(log));
        Assertions.assertTrue(Files.isRegularFile(output.resolve("root-model.fmu")));
    }

    @Test
    void mainCreatesFmuInTargetFromResourceModel() throws Exception {
        Path outputDir = Paths.get("target", "FmuPackerTest", "mainCreatesFmuInTargetFromResourceModel");
        Files.createDirectories(outputDir);

        Path archive = outputDir.resolve("test-model.fmu");
        Files.deleteIfExists(archive);

        FmuPacker.main(new String[]{
                Paths.get("src", "test", "resources", "model").toString(),
                outputDir.toString(),
                "test-model"
        });

        Assertions.assertTrue(Files.exists(archive));

        try (ZipFile zipFile = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            Assertions.assertNotNull(zipFile.getEntry("modelDescription.xml"));
            Assertions.assertNotNull(zipFile.getEntry("binaries/"));
            Assertions.assertNotNull(zipFile.getEntry("binaries/linux64/test-model.so"));
            Assertions.assertNotNull(zipFile.getEntry("binaries/aarch64-linux/test-model.so"));
            Assertions.assertNotNull(zipFile.getEntry("binaries/darwin64/test-model.dylib"));
            Assertions.assertNotNull(zipFile.getEntry("binaries/win64/test-model.dll"));
            Assertions.assertNull(zipFile.getEntry("binaries/linux64/unifmu.so"));
            Assertions.assertNotNull(zipFile.getEntry("resources/"));
            Assertions.assertNotNull(zipFile.getEntry("resources/launch.toml"));
            Assertions.assertNotNull(zipFile.getEntry("resources/log4j2.xml"));
            Assertions.assertNotNull(zipFile.getEntry("resources/HardwareInterface.vdmrt"));
            Assertions.assertNotNull(zipFile.getEntry("resources/System.vdmrt"));
            boolean usesFatJar = zipFile.getEntry("resources/vdmfmu-jar-with-dependencies.jar") != null;
            if (!usesFatJar) {
                Assertions.assertNotNull(zipFile.getEntry("resources/classes/org/overturetool/fmi/fmu/unifmu/FmuPacker.class"));
                Assertions.assertTrue(zipFile.stream().anyMatch(entry ->
                        entry.getName().startsWith("resources/runtime-libs/unifmu-java-runtime-")
                                && entry.getName().endsWith(".jar")));
            }

            String modelDescription = new String(zipFile.getInputStream(zipFile.getEntry("modelDescription.xml")).readAllBytes(), StandardCharsets.UTF_8);
            Assertions.assertTrue(modelDescription.contains("modelName=\"test-model\""));
            Assertions.assertTrue(modelDescription.contains("modelIdentifier=\"test-model\""));
            for (var category : VdmFmiModel.LogCategory.values()) {
                Assertions.assertTrue(modelDescription.contains(
                        "<Category name=\"" + category.categoryName() + "\""),
                        "Missing log category: " + category.categoryName());
            }
            for (var status : Fmi2Status.values()) {
                if (status != Fmi2Status.OK) {
                    Assertions.assertTrue(modelDescription.contains(
                            "<Category name=\"logStatus" + status.name() + "\""),
                            "Missing FMI status log category: " + status);
                }
            }
            Assertions.assertTrue(modelDescription.contains(
                    "<Category name=\"logUnifmuMessages\" description="));

            String launchToml = new String(zipFile.getInputStream(zipFile.getEntry("resources/launch.toml")).readAllBytes(), StandardCharsets.UTF_8);
            Assertions.assertTrue(launchToml.contains("-Dunifmu.model.impl=org.overturetool.fmi.fmu.unifmu.model.VdmRuntimeFmiModel"));
            Assertions.assertTrue(launchToml.contains("org.intocps.unifmu.Main"));
            Assertions.assertTrue(launchToml.contains("-Dunifmu.launch.mode=local"));
            Assertions.assertTrue(launchToml.contains("-Dunifmu.fmi.version=fmi2"));
            Assertions.assertTrue(launchToml.contains("-Dlog4j.configurationFile=log4j2.xml"));
            if (usesFatJar) {
                Assertions.assertTrue(launchToml.contains("\"-cp\", \"vdmfmu-jar-with-dependencies.jar\""));
            } else {
                Assertions.assertTrue(launchToml.contains("\"-cp\", \"classes/:runtime-libs/*\""));
                Assertions.assertTrue(launchToml.contains("\"-cp\", \"classes/;runtime-libs/*\""));
            }
            Assertions.assertFalse(launchToml.contains("resources/log4j2.xml"));
            Assertions.assertFalse(launchToml.contains("resources/vdmfmu-jar-with-dependencies.jar"));
            Assertions.assertFalse(launchToml.contains("-agentlib:jdwp"));
        }
    }

    @Test
    void debugArgumentAddsSuspendingJvmDebuggerAndPrintsConnectionDetails() throws Exception {
        Path outputDir = Paths.get("target", "FmuPackerTest", "debugArgumentAddsSuspendingJvmDebugger");
        Files.createDirectories(outputDir);

        Path archive = outputDir.resolve("debug-model.fmu");
        Files.deleteIfExists(archive);
        ByteArrayOutputStream consoleOutput = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;

        try (PrintStream capturedOut = new PrintStream(consoleOutput, true, StandardCharsets.UTF_8)) {
            System.setOut(capturedOut);
            FmuPacker.main(new String[]{
                    Paths.get("src", "test", "resources", "model").toString(),
                    outputDir.toString(),
                    "debug-model",
                    "--debug=5007"
            });
        } finally {
            System.setOut(originalOut);
        }

        Assertions.assertTrue(consoleOutput.toString(StandardCharsets.UTF_8)
                .contains("publish it with -p 5007:5007"));

        try (ZipFile zipFile = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            String launchToml = new String(
                    zipFile.getInputStream(zipFile.getEntry("resources/launch.toml")).readAllBytes(),
                    StandardCharsets.UTF_8);
            Assertions.assertTrue(launchToml.contains(
                    "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=*:5007"));
        }
    }
}
