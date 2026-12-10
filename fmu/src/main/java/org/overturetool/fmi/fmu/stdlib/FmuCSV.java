package org.overturetool.fmi.fmu.stdlib;

import com.fujitsu.vdmj.runtime.VDMFunction;
import com.fujitsu.vdmj.runtime.VDMOperation;
import com.fujitsu.vdmj.runtime.ValueException;
import com.fujitsu.vdmj.values.Value;

import java.lang.reflect.Method;

public class FmuCSV {
    private static final Method FERROR = StandardDelegate.method("CSV", "ferror");
    private static final Method FWRITEVAL = StandardDelegate.method("CSV", "fwriteval", Value.class, Value.class, Value.class);
    private static final Method FREADVAL = StandardDelegate.method("CSV", "freadval", Value.class, Value.class);
    private static final Method FLINECOUNT = StandardDelegate.method("CSV", "flinecount", Value.class);

    @VDMOperation
    public static Value ferror() throws ValueException {
        return StandardDelegate.invoke(FERROR);
    }

    @VDMFunction
    public static Value fwriteval(Value filename, Value value, Value directive) throws ValueException {
        return StandardDelegate.invoke(FWRITEVAL, StandardDelegate.resolveWrite(filename), value, directive);
    }

    @VDMFunction
    public static Value freadval(Value filename, Value index) throws ValueException {
        return StandardDelegate.invoke(FREADVAL, StandardDelegate.resolveRead(filename), index);
    }

    @VDMFunction
    public static Value flinecount(Value filename) throws ValueException {
        return StandardDelegate.invoke(FLINECOUNT, StandardDelegate.resolveRead(filename));
    }
}
