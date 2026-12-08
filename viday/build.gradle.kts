// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.kotlin.jvm) apply false
    alias(libs.plugins.android.library) apply false
    // ЛР7: статический анализ Kotlin (Cyclomatic Complexity <= 10 + ktlint style).
    alias(libs.plugins.detekt) apply false
}

// ЛР7: метрики Холстеда для мобильного приложения (тот же скрипт, что и в бэке).
tasks.register<Exec>("halsteadCheck") {
    description = "ЛР7: проверка сложности по Холстеду для Kotlin-исходников приложения"
    group = "verification"
    workingDir = rootProject.projectDir
    commandLine(
        "python3",
        rootProject.projectDir.parentFile.resolve("quality/halstead_check.py").absolutePath,
        "--root", rootProject.projectDir.absolutePath,
        "--json-out", "build/reports/halstead.json",
    )
}

subprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")

    extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        buildUponDefaultConfig = false
        allRules = false
        parallel = true
    }

    // ЛР7: жёстко фиксируем jvm-target для detekt. По умолчанию плагин берёт
    // версию JVM, на которой запущен Gradle; на раннере CI это JDK 25, а
    // detekt 1.23.8 поддерживает только <= 22 и падает с
    // "Invalid value (25) passed to --jvm-target". 17 совпадает с toolchain
    // бэкенда и одинаково работает на любой JDK раннера.
    tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
        jvmTarget = "17"
    }

    dependencies {
        // ktlint ruleset в составе detekt — официальный Kotlin code style.
        add("detektPlugins", "io.gitlab.arturbosch.detekt:detekt-formatting:1.23.8")
    }
}
