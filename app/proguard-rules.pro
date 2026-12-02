# R8 rules for the NLG release build.

# Enum names appear in file formats and stored values (recipes, settings, intent extras such as SCREEN):
# do not rename them, otherwise stored values no longer match and the lab cannot read the recipes.
-keepclassmembernames enum app.nlg.** { *; }
-keepclassmembers enum app.nlg.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Kotlin side of the engine: JNI functions are bound by class and method names. The default rule keeps the
# native methods; the whole package stays unchanged so that parameter and return types match as well.
-keep class app.nlg.core.engine.** { *; }

# Line numbers for readable crash reports (translate back with mapping.txt)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
