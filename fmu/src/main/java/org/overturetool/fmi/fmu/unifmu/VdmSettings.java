package org.overturetool.fmi.fmu.unifmu;

import com.fujitsu.vdmj.Settings;
import com.fujitsu.vdmj.config.Properties;
import org.overturetool.fmi.fmu.vdmj.FmiCoSimClassInterpreter;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class VdmSettings {
    public static final int MODEL_REFERENCE_START = 100;
    public static final int RT_LOG_PREFIX_REFERENCE = 29;
    public static final int IO_BASE_DIRECTORY_REFERENCE = 30;
    public static volatile Path ioBaseDirectory;

    public record Parameter(int reference, String name, FmuPacker.Type type, Object defaultValue,
                            Consumer<Object> apply) {
        public FmuPacker.ScalarVariable scalarVariable() {
            return new FmuPacker.ScalarVariable(reference, name, type, FmuPacker.Variability.fixed,
                    FmuPacker.Causality.parameter, null, defaultValue);
        }
    }

    private static Parameter bool(int id, String name, boolean value, Consumer<Boolean> setter) {
        return new Parameter(id, name, FmuPacker.Type.Boolean, value, v -> setter.accept((Boolean) v));
    }

    private static Parameter integer(int id, String name, int value, Consumer<Integer> setter) {
        return new Parameter(id, name, FmuPacker.Type.Integer, value, v -> setter.accept((Integer) v));
    }

    private static Parameter string(int id, String name, String value, Consumer<String> setter) {
        return new Parameter(id, name, FmuPacker.Type.String, value, v -> setter.accept((String) v));
    }

    private static final List<Parameter> PARAMETERS = List.of(
            bool(0, "vdm.settings.prechecks", Settings.prechecks, v -> Settings.prechecks = v),
            bool(1, "vdm.settings.postchecks", Settings.postchecks, v -> Settings.postchecks = v),
            bool(2, "vdm.settings.invchecks", Settings.invchecks, v -> Settings.invchecks = v),
            bool(3, "vdm.settings.dynamictypechecks", Settings.dynamictypechecks, v -> Settings.dynamictypechecks = v),
            bool(4, "vdm.settings.measureChecks", Settings.measureChecks, v -> Settings.measureChecks = v),
            bool(5, "vdm.settings.exceptions", Settings.exceptions, v -> Settings.exceptions = v),
            bool(6, "vdm.settings.verbose", Settings.verbose, v -> Settings.verbose = v),
            bool(7, "vdm.settings.strict", Settings.strict, v -> Settings.strict = v),
            bool(8, "vdm.properties.tc_skip_recursive_check", Properties.tc_skip_recursive_check, v -> Properties.tc_skip_recursive_check = v),
            bool(9, "vdm.properties.tc_skip_cyclic_check", Properties.tc_skip_cyclic_check, v -> Properties.tc_skip_cyclic_check = v),
            integer(10, "vdm.properties.pog_max_alt_paths", Properties.pog_max_alt_paths, v -> Properties.pog_max_alt_paths = v),
            integer(11, "vdm.properties.scheduler_fcfs_timeslice", Properties.scheduler_fcfs_timeslice, v -> Properties.scheduler_fcfs_timeslice = v),
            integer(12, "vdm.properties.scheduler_virtual_timeslice", Properties.scheduler_virtual_timeslice, v -> Properties.scheduler_virtual_timeslice = v),
            integer(13, "vdm.properties.scheduler_jitter", Properties.scheduler_jitter, v -> Properties.scheduler_jitter = v),
            integer(14, "vdm.properties.traces_max_repeats", Properties.traces_max_repeats, v -> Properties.traces_max_repeats = v),
            bool(15, "vdm.properties.traces_save_state", Properties.traces_save_state, v -> Properties.traces_save_state = v),
            integer(16, "vdm.properties.traces_max_arg_length", Properties.traces_max_arg_length, v -> Properties.traces_max_arg_length = v),
            integer(17, "vdm.properties.rt_duration_default", Properties.rt_duration_default, v -> Properties.rt_duration_default = v),
            bool(18, "vdm.properties.rt_duration_transactions", Properties.rt_duration_transactions, v -> Properties.rt_duration_transactions = v),
            bool(19, "vdm.properties.rt_log_instvarchanges", Properties.rt_log_instvarchanges, v -> Properties.rt_log_instvarchanges = v),
            integer(20, "vdm.properties.rt_max_periodic_overlaps", Properties.rt_max_periodic_overlaps, v -> Properties.rt_max_periodic_overlaps = v),
            bool(21, "vdm.properties.rt_diags_guards", Properties.rt_diags_guards, v -> Properties.rt_diags_guards = v),
            bool(22, "vdm.properties.rt_diags_timestep", Properties.rt_diags_timestep, v -> Properties.rt_diags_timestep = v),
            integer(23, "vdm.properties.in_powerset_limit", Properties.in_powerset_limit, v -> Properties.in_powerset_limit = v),
            integer(24, "vdm.properties.in_typebind_limit", Math.toIntExact(Properties.in_typebind_limit), v -> Properties.in_typebind_limit = v.longValue()),
            bool(25, "vdm.properties.in_init_checks", Properties.in_init_checks, v -> Properties.in_init_checks = v),
            bool(26, "vdm.properties.in_undefined_evals", Properties.in_undefined_evals, v -> Properties.in_undefined_evals = v),
            string(27, "vdm.properties.debug_link_class", Properties.debug_link_class == null ? "" : Properties.debug_link_class, v -> Properties.debug_link_class = v.isEmpty() ? null : v),
            integer(28, "vdm.properties.diag_max_stack", Properties.diag_max_stack, v -> Properties.diag_max_stack = v),
            string(RT_LOG_PREFIX_REFERENCE, "vdm.rt_log_prefix", "", v -> {
                FmiCoSimClassInterpreter.rtLogFilePrefix = v.isEmpty() ? null : v;
            }),
            string(IO_BASE_DIRECTORY_REFERENCE, "vdm.io_base_directory", "",
                    v -> ioBaseDirectory = v.isEmpty() ? null : Path.of(v).toAbsolutePath().normalize())
    );

    private static final Map<Integer, Parameter> BY_REFERENCE;

    static {
        Map<Integer, Parameter> parameters = new LinkedHashMap<>();
        for (Parameter parameter : PARAMETERS) {
            if (parameter.reference() < 0 || parameter.reference() >= MODEL_REFERENCE_START
                    || parameters.put(parameter.reference(), parameter) != null) {
                throw new IllegalStateException("Invalid or duplicate VDM parameter reference: " + parameter.reference());
            }
        }
        BY_REFERENCE = Map.copyOf(parameters);
    }

    private VdmSettings() {
    }

    public static List<Parameter> parameters() {
        return PARAMETERS;
    }

    public static Parameter byReference(int reference) {
        return BY_REFERENCE.get(reference);
    }

    public static Map<Integer, Object> defaults() {
        Map<Integer, Object> values = new LinkedHashMap<>();
        PARAMETERS.forEach(parameter -> values.put(parameter.reference(), parameter.defaultValue()));
        return values;
    }

    public static void apply(Map<Integer, Object> values) {
        PARAMETERS.forEach(parameter -> parameter.apply().accept(values.get(parameter.reference())));
    }
}
