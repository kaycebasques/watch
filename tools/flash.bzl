"""Macros for flashing Wear OS APKs with Bazel's hermetic adb."""

load("@rules_shell//shell:sh_binary.bzl", "sh_binary")

def wear_flash(name, apk, activity = "", **kwargs):
    """Defines a runnable target that installs (and optionally launches) an APK via hermetic adb.

    Args:
        name: Name of the runnable sh_binary target (e.g., "flash").
        apk: Label of the APK file target (e.g., ":app.apk").
        activity: Optional component name to launch after install
            (e.g., "dev.kayce.watch.helloworld/.MainActivity").
        **kwargs: Additional attributes forwarded to sh_binary.
    """
    sh_binary(
        name = name,
        srcs = ["//tools:flash.sh"],
        args = [
            "$(rlocationpath @androidsdk//:platform-tools/adb)",
            "$(rlocationpath " + apk + ")",
            activity,
        ],
        data = [
            "@androidsdk//:platform-tools/adb",
            apk,
        ],
        deps = ["@rules_shell//shell/runfiles"],
        **kwargs
    )
