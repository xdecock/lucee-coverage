package io.github.xdecock.luceecoverage.analysis;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The reflection {@link LegacyParser} and {@link LegacyTree} need to read the parse tree of Lucee 5.3 to 7.0.0.295 without linking a Lucee type.
 * Methods are looked up on the declared methods of a class and its supertypes, not with {@code getMethods()}: that call fails with a
 * {@link NoClassDefFoundError} on the page context of Lucee 7.0.0.294, which has methods whose types are not there.
 */
final class Reflect {

    private Reflect() {
    }

    /** The value of a field of an object or of one of its superclasses (private ones too), null when there is no such field or it holds null. */
    static Object field(Object object, String name) {
        if (object == null) {
            return null;
        }
        for (Class<?> type = object.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(object);
            } catch (NoSuchFieldException e) {
                // the superclass
            } catch (IllegalAccessException | RuntimeException e) {
                throw new IllegalStateException("cannot read " + type.getName() + "." + name + ": " + e, e);
            }
        }
        return null;
    }

    /** Every instance field of an object and of its superclasses. */
    static List<Field> fields(Object object) {
        List<Field> all = new ArrayList<>();
        for (Class<?> type = object.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    all.add(field);
                }
            }
        }
        return all;
    }

    /** The simple name of the class of an object, "" for null. */
    static String className(Object object) {
        return object == null ? "" : object.getClass().getSimpleName();
    }

    /** Whether the class or one of its supertypes has this name. */
    static boolean isA(Object object, String typeName) {
        return object != null && isA(object.getClass(), typeName, new IdentityHashMap<Class<?>, Boolean>());
    }

    private static boolean isA(Class<?> type, String name, Map<Class<?>, Boolean> seen) {
        if (type == null || seen.put(type, Boolean.TRUE) != null) {
            return false;
        }
        if (type.getName().equals(name)) {
            return true;
        }
        for (Class<?> parent : type.getInterfaces()) {
            if (isA(parent, name, seen)) {
                return true;
            }
        }
        return isA(type.getSuperclass(), name, seen);
    }

    static boolean isA(Object object, String[] typeNames) {
        for (String name : typeNames) {
            if (isA(object, name)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the object has a method of this name that takes no argument. */
    static boolean has(Object object, String name) {
        return find(object, null, name, new Object[0]) != null;
    }

    /** Calls a method found by name and by the arguments it accepts; a failure of the method is rethrown as an unchecked exception. */
    static Object call(Object target, String name, Object... args) {
        return callOn(target, null, name, args);
    }

    /** As {@link #call}, looking first in the type of that name (an interface or a class of the engine) when the target is an instance of it. */
    static Object callOn(Object target, String typeName, String name, Object... args) {
        Method method = find(target, typeName, name, args);
        if (method == null) {
            throw new IllegalStateException("no method " + className(target) + "." + name + "/" + args.length);
        }
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(name + " failed: " + cause, cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(name + " is not accessible: " + e, e);
        }
    }

    private static Method find(Object target, String typeName, String name, Object[] args) {
        if (target == null) {
            return null;
        }
        List<Class<?>> start = new ArrayList<>();
        if (typeName != null) {
            Class<?> named = named(target.getClass(), typeName);
            if (named != null) {
                start.add(named);
            }
        }
        start.add(target.getClass());
        for (Class<?> type : start) {
            Method found = search(type, name, args, new IdentityHashMap<Class<?>, Boolean>());
            if (found != null) {
                found.setAccessible(true);
                return found;
            }
        }
        return null;
    }

    private static Class<?> named(Class<?> from, String typeName) {
        try {
            ClassLoader loader = from.getClassLoader();
            return Class.forName(typeName, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Method search(Class<?> type, String name, Object[] args, Map<Class<?>, Boolean> seen) {
        if (type == null || seen.put(type, Boolean.TRUE) != null) {
            return null;
        }
        Method[] declared;
        try {
            declared = type.getDeclaredMethods();
        } catch (LinkageError e) {
            declared = new Method[0]; // a type the class cannot be fully read for: its supertypes may still answer
        }
        for (Method method : declared) {
            if (method.getName().equals(name) && !method.isBridge() && accepts(method.getParameterTypes(), args)) {
                return method;
            }
        }
        Method found = search(type.getSuperclass(), name, args, seen);
        for (Class<?> parent : type.getInterfaces()) {
            if (found != null) {
                break;
            }
            found = search(parent, name, args, seen);
        }
        return found;
    }

    private static boolean accepts(Class<?>[] types, Object[] args) {
        if (types.length != args.length) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            Object arg = args[i];
            boolean ok;
            if (arg == null) {
                ok = !types[i].isPrimitive();
            } else if (types[i].isPrimitive()) {
                ok = (types[i] == boolean.class && arg instanceof Boolean) || (types[i] == int.class && arg instanceof Integer);
            } else {
                ok = types[i].isInstance(arg);
            }
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
