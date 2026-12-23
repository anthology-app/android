# JNI entry points and service adapters retain their declared platform names.
-keepclasseswithmembernames class * { native <methods>; }
# Preserve callable storage compatibility boundaries for signed in-place migration
# verification. Names may still be obfuscated; fixture tooling verifies the R8 map ID.
-keep,allowobfuscation class com.vysp3r.anthology.NativeSecurity { public *; }
-keep,allowobfuscation class com.vysp3r.anthology.OfflineUnlock { public *; }
-keep,allowobfuscation class com.vysp3r.anthology.ManagedMediaStore { public *; }
# NewPipe uses Rhino 1.8.1 JavaScript.run/compileOrThrow, both of
# which call Context.setInterpretedMode(true) before evaluating player scripts.
# Keep the constructors loaded by Context/VMBridge/RegExpProxy through Kit,
# and the safe built-ins initialized by LazilyLoadedCtor. Let R8 remove unused
# desktop scripting engines, bytecode generators and Java-bean converters.
-keep class org.mozilla.javascript.Interpreter { public <init>(); }
-keep class org.mozilla.javascript.jdk18.VMBridge_jdk18 { public <init>(); }
-keep class org.mozilla.javascript.regexp.RegExpImpl { public <init>(); }
# RegExpImpl.register adds this second lazy constructor, independently of the
# ScriptRuntime safe built-ins below. Retain its reflected init entry point too.
-keep class org.mozilla.javascript.regexp.NativeRegExp {
    <init>();
    public static void init(...);
}
-keep class org.mozilla.javascript.NativeContinuation {
    public <init>();
    public static void init(...);
}
-keep class org.mozilla.javascript.typedarrays.Native* {
    public <init>();
    public static void init(...);
}
# ScriptRuntime resolves these core class identities by name; their reachable
# members remain eligible for shrinking rather than retaining the whole runtime.
-keepnames class org.mozilla.javascript.Context
-keepnames class org.mozilla.javascript.ContextFactory
-keepnames interface org.mozilla.javascript.Function
-keepnames class org.mozilla.javascript.ScriptableObject

# Rhino's optional JavaToJSONConverters.BEAN lambda references desktop JavaBeans.
# In pinned Rhino 1.8.1 the sole external converter reference is Context's STRING
# default; neither NewPipe nor Anthology selects BEAN or exposes Java host objects
# to the safe player-script scope. The shared converter initializer constructs
# every optional lambda, so R8 diagnoses these types before removing dead fields.
# Suppress only that unused desktop converter's five absent Android types, and
# recheck converter reachability when upgrading Rhino/NewPipe.
-dontwarn java.beans.BeanDescriptor
-dontwarn java.beans.BeanInfo
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor
