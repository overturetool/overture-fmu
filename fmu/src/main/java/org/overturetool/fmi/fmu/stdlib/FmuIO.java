package org.overturetool.fmi.fmu.stdlib;

import com.fujitsu.vdmj.runtime.Context;
import com.fujitsu.vdmj.runtime.VDMFunction;
import com.fujitsu.vdmj.runtime.VDMOperation;
import com.fujitsu.vdmj.runtime.ValueException;
import com.fujitsu.vdmj.values.SeqValue;
import com.fujitsu.vdmj.values.Value;

import java.lang.reflect.Method;

public class FmuIO {
    private static final Method WRITEVAL = StandardDelegate.method("IO", "writeval", Value.class);
    private static final Method FWRITEVAL = StandardDelegate.method("IO", "fwriteval", Value.class, Value.class, Value.class);
    private static final Method FREADVAL = StandardDelegate.method("IO", "freadval", Value.class, Context.class);
    private static final Method FECHO = StandardDelegate.method("IO", "fecho", Value.class, Value.class, Value.class);
    private static final Method FERROR = StandardDelegate.method("IO", "ferror");
    private static final Method STRING_OF = StandardDelegate.method("IO", "stringOf", Value.class);
    private static final Method PRINT = StandardDelegate.method("IO", "print", Value.class);
    private static final Method PRINTLN = StandardDelegate.method("IO", "println", Value.class);
    private static final Method PRINTF = StandardDelegate.method("IO", "printf", Value.class, Value.class);

    @VDMFunction
    public static Value writeval(Value value) throws ValueException {
        return StandardDelegate.invoke(WRITEVAL, value);
    }

    @VDMFunction(params = {SeqValue.class, Value.class, Value.class})
    public static Value fwriteval(Value filename, Value value, Value directive) throws ValueException {
        return StandardDelegate.invoke(FWRITEVAL, StandardDelegate.resolveWrite(filename), value, directive);
    }

    @VDMFunction(params = {SeqValue.class})
    public static Value freadval(Value filename, Context context) throws ValueException {
        return StandardDelegate.invoke(FREADVAL, StandardDelegate.resolveRead(filename), context);
    }

    @VDMOperation(params = {SeqValue.class, SeqValue.class, Value.class})
    public static Value fecho(Value filename, Value text, Value directive) throws ValueException {
        return StandardDelegate.invoke(FECHO, StandardDelegate.resolveWrite(filename), text, directive);
    }

    @VDMOperation
    public static Value ferror() throws ValueException {
        return StandardDelegate.invoke(FERROR);
    }

    public static String stringOf(Value value) throws ValueException {
        return StandardDelegate.invoke(String.class, STRING_OF, value);
    }

    @VDMOperation
    public static Value print(Value value) throws ValueException {
        return StandardDelegate.invoke(PRINT, value);
    }

    @VDMOperation
    public static Value println(Value value) throws ValueException {
        return StandardDelegate.invoke(PRINTLN, value);
    }

    @VDMOperation(params = {SeqValue.class, SeqValue.class})
    public static Value printf(Value format, Value values) throws ValueException {
        return StandardDelegate.invoke(PRINTF, format, values);
    }
}
