package org.overturetool.fmi.fmu.unifmu;

import com.fujitsu.vdmj.Settings;
import com.fujitsu.vdmj.config.Properties;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VdmSettingsTest {
    public static class InitialValueProbe {
        public static void main(String[] args) {
            Settings.prechecks = false;
            Properties.rt_duration_default = 37;
            if (!Boolean.FALSE.equals(VdmSettings.byReference(0).defaultValue())
                    || !Integer.valueOf(37).equals(VdmSettings.byReference(17).defaultValue())) {
                throw new AssertionError("Defaults did not come from VDMJ");
            }
        }
    }

    @Test
    void defaultsAreReadFromVdmjAtMappingInitialization() throws Exception {
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(javaExecutable, "-cp", System.getProperty("java.class.path"),
                InitialValueProbe.class.getName()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    @Test
    void mappedParametersApplyToTheirVdmjFields() throws Exception {
        Map<Integer, Object> values = VdmSettings.defaults();
        var names = new HashSet<String>();
        for (var parameter : VdmSettings.parameters()) {
            assertTrue(names.add(parameter.name()));
            assertTrue(parameter.reference() >= 0 && parameter.reference() < VdmSettings.MODEL_REFERENCE_START);
            Object value = switch (parameter.type()) {
                case Boolean -> !(Boolean) parameter.defaultValue();
                case Integer -> (Integer) parameter.defaultValue() + 1;
                case String -> "test.DebugLink";
                case Real -> throw new AssertionError("Unexpected real parameter");
            };
            values.put(parameter.reference(), value);
        }
        try {
            VdmSettings.apply(values);
            for (var parameter : VdmSettings.parameters()) {
                if (parameter.reference() == VdmSettings.RT_LOG_PREFIX_REFERENCE) {
                    continue;
                }
                if (parameter.reference() == VdmSettings.IO_BASE_DIRECTORY_REFERENCE) {
                    assertEquals(Path.of((String) values.get(parameter.reference())).toAbsolutePath().normalize(),
                            VdmSettings.ioBaseDirectory, parameter.name());
                    continue;
                }
                boolean setting = parameter.name().startsWith("vdm.settings.");
                String fieldName = parameter.name().substring(parameter.name().lastIndexOf('.') + 1);
                Object actual = (setting ? Settings.class : Properties.class).getField(fieldName).get(null);
                if (actual instanceof Long number) {
                    actual = Math.toIntExact(number);
                }
                assertEquals(values.get(parameter.reference()), actual, parameter.name());
            }
        } finally {
            VdmSettings.apply(VdmSettings.defaults());
        }
    }
}
