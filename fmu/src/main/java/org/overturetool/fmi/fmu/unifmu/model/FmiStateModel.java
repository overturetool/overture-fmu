package org.overturetool.fmi.fmu.unifmu.model;

import org.intocps.unifmu.model.fmi2.Fmi2Model;
import org.overturetool.fmi.fmu.unifmu.FmuPacker;
import org.overturetool.fmi.fmu.unifmu.VdmSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

public abstract class FmiStateModel implements Fmi2Model {
    final static Logger logger = LoggerFactory.getLogger(FmiStateModel.class);
    String modelName;
    final Map<Integer, Object> inputs = new HashMap<>();
    final Map<Integer, Object> outputs = new HashMap<>();
    protected final Map<Integer, Object> vdmSettings = VdmSettings.defaults();
    protected final Map<Integer, Object> modelParameterValues = new HashMap<>();
    List<FmuPacker.ScalarVariable> interfaceReferences = new ArrayList<>();
    private Map<Integer, FmuPacker.ScalarVariable> referencesById = Map.of();
    private boolean settingsFrozen;

    protected void setInterfaceReferences(List<FmuPacker.ScalarVariable> interfaceReferences) {
        logger.debug("Setting interface references: {}", interfaceReferences);
        this.interfaceReferences = interfaceReferences;
        var references = new HashMap<Integer, FmuPacker.ScalarVariable>();
        for (var variable : interfaceReferences) {
            if (references.put(variable.valueReference(), variable) != null) {
                throw new IllegalArgumentException("Duplicate value reference: " + variable.valueReference());
            }
        }
        referencesById = Map.copyOf(references);
    }

    abstract protected void setLexValue(FmuPacker.ScalarVariable var, Object value);

    protected void freezeVdmSettings() {
        settingsFrozen = true;
    }

    protected void applyVdmSettings() {
        VdmSettings.apply(vdmSettings);
    }

    protected void reapplyModelParameters() {
        modelParameterValues.forEach((reference, value) -> setLexValue(referencesById.get(reference), value));
        inputs.forEach((reference, value) -> setLexValue(referencesById.get(reference), value));
    }

    <T> Fmi2Status setInput(Iterable<Integer> references, Iterable<T> values, FmuPacker.Type type) {
        var success = true;
        Iterator<Integer> refIt = references.iterator();
        Iterator<T> valIt = values.iterator();

        while (refIt.hasNext() && valIt.hasNext()) {
            Integer ref = refIt.next();
            T value = valIt.next();

            var modelVariable = referencesById.get(ref);
            if (modelVariable == null || modelVariable.type() != type || value == null) {
                logger.warn("Invalid FMI {} reference or value: {}", type, ref);
                success = false;
                continue;
            }

            if (VdmSettings.byReference(ref) != null) {
                if (settingsFrozen) {
                    logger.warn("Cannot change fixed VDM setting {} after initialization", modelVariable.name());
                    success = false;
                } else {
                    vdmSettings.put(ref, value);
                }
                continue;
            }

            switch (modelVariable.causality()) {
                case parameter, calculatedParameter -> {
                    setLexValue(modelVariable, value);
                    modelParameterValues.put(ref, value);
                }
                case input -> {
                    inputs.put(ref, value);
                    if(!settingsFrozen) {
                        setLexValue(modelVariable, value);
                    }
                }
                case output, local, independent -> {
                    logger.warn("Cannot set FMI {} variable {}", modelVariable.causality(), modelVariable.name());
                    success = false;
                }
            }


        }

        if (refIt.hasNext() || valIt.hasNext()) {
            logger.warn("FMI references and values have different lengths");
            success = false;
        }

        return success ? Fmi2Status.OK : Fmi2Status.Error;
    }

//    protected abstract <T> void setLexInstanceVariable(FmuPacker.ScalarVariable modelVariable, T value);

    @Override
    public Fmi2Status fmi2SetReal(Iterable<Integer> references, Iterable<Double> values) throws Exception {
        return setInput(references, values, FmuPacker.Type.Real);
    }

    @Override
    public Fmi2Status fmi2SetInteger(Iterable<Integer> references, Iterable<Integer> values) throws Exception {
        return setInput(references, values, FmuPacker.Type.Integer);
    }

    @Override
    public Fmi2Status fmi2SetBoolean(Iterable<Integer> references, Iterable<Boolean> values) throws Exception {
        return setInput(references, values, FmuPacker.Type.Boolean);
    }

    @Override
    public Fmi2Status fmi2SetString(Iterable<Integer> references, Iterable<String> values) throws Exception {
        return setInput(references, values, FmuPacker.Type.String);
    }

    private <T> Fmi2GetValuePair<T> getOutputs(Class<T> clz, Iterable<Integer> references) {
        logger.debug("Getting outputs of type {} for references: {}", clz.getSimpleName(), references);
        var values = new ArrayList<T>();
        for (Integer reference : references) {
            Object value = outputs.containsKey(reference) ? outputs.get(reference) : vdmSettings.get(reference);
            if (!clz.isInstance(value)) {
                logger.warn("FMI reference {} is unavailable or not of type {}", reference, clz.getSimpleName());
                return new Fmi2GetValuePair<>(Fmi2Status.Error, List.of());
            }
            values.add(clz.cast(value));
        }
        return new Fmi2GetValuePair<>(Fmi2Status.OK, values);
    }

    @Override
    public Fmi2GetValuePair<Double> fmi2GetReal(Iterable<Integer> references) throws Exception {
        return getOutputs(Double.class, references);
    }

    @Override
    public Fmi2GetValuePair<Integer> fmi2GetInteger(Iterable<Integer> references) throws Exception {
        return getOutputs(Integer.class, references);
    }

    @Override
    public Fmi2GetValuePair<Boolean> fmi2GetBoolean(Iterable<Integer> references) throws Exception {
        return getOutputs(Boolean.class, references);
    }

    @Override
    public Fmi2GetValuePair<String> fmi2GetString(Iterable<Integer> references) throws Exception {
        return getOutputs(String.class, references);
    }
}
