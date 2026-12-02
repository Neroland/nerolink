// =====================================================================
// Intentionally inert.
//
// Stonecutter repoints rootProject.buildFileName to `stonecutter.gradle.kts`
// (see settings.gradle.kts), so THIS file is not the root build script.
// All shared root config (allprojects/subprojects, java toolchain, the
// Buildship-nature strip, repositories, and the shared-common source roots
// ext.commonJava/ext.commonResources) lives in stonecutter.gradle.kts.
//
// Kept only so Dependabot's Gradle updater finds the Gradle project: it
// refuses a repository without a root build.gradle / build.gradle.kts.
// =====================================================================
