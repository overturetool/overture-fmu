package org.overturetool.fmi.fmu.stdlib;

import com.fujitsu.vdmj.runtime.Delegate;
import com.fujitsu.vdmj.runtime.ValueException;
import com.fujitsu.vdmj.values.SeqValue;
import com.fujitsu.vdmj.values.Value;
import org.overturetool.fmi.fmu.unifmu.VdmSettings;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

final class StandardDelegate {
    private StandardDelegate() {
    }

    static Method method(String className, String name, Class<?>... parameters) {
        try {
            return Delegate.class.getClassLoader().loadClass(className).getMethod(name, parameters);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot find standard VDM delegate " + className + "." + name, e);
        }
    }

    static Value invoke(Method method, Object... args) throws ValueException {
        return invoke(Value.class, method, args);
    }

    static <T> T invoke(Class<T> resultType, Method method, Object... args) throws ValueException {
        try {
            return resultType.cast(method.invoke(null, args));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot access standard VDM delegate " + method, e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ValueException valueException) {
                throw valueException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Standard VDM delegate failed: " + method, cause);
        }
    }

    static Value resolveRead(Value filename) throws ValueException {
        return resolve(filename, true);
    }

    static Value resolveWrite(Value filename) throws ValueException {
        return resolve(filename, false);
    }

    private static Value resolve(Value filename, boolean preferExisting) throws ValueException {
        String text = filename.stringValue(null);
        if (text.isEmpty()) {
            return filename;
        }
        Path path = Path.of(text);
        Path base = VdmSettings.ioBaseDirectory;
        if (path.isAbsolute() || base == null || (preferExisting && !Files.notExists(path))) {
            return filename;
        }
        return new SeqValue(base.resolve(path).normalize().toString());
    }
}
