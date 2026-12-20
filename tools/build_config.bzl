"""Hermetic Starlark helpers for injecting untracked build-time secrets (e.g. API keys)."""

StringFlagInfo = provider(
    doc = "Carries a string build-setting value.",
    fields = ["value"],
)

def _string_flag_impl(ctx):
    return StringFlagInfo(value = ctx.build_setting_value)

string_flag = rule(
    implementation = _string_flag_impl,
    build_setting = config.string(flag = True),
    doc = "A command-line string build flag usable without external dependencies.",
)

def _java_escape(s):
    return (
        s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
    )

def _generate_build_config_impl(ctx):
    out = ctx.actions.declare_file(ctx.attr.class_name + ".java")
    lines = [
        "package %s;" % ctx.attr.package_name,
        "",
        "public final class %s {" % ctx.attr.class_name,
        "  private %s() {}" % ctx.attr.class_name,
    ]
    for field_name, flag_target in sorted(ctx.attr.string_fields.items()):
        value = flag_target[StringFlagInfo].value
        lines.append("  public static final String %s = \"%s\";" % (field_name, _java_escape(value)))
    lines.append("}")
    lines.append("")
    ctx.actions.write(output = out, content = "\n".join(lines))
    return [DefaultInfo(files = depset([out]))]

generate_build_config = rule(
    implementation = _generate_build_config_impl,
    attrs = {
        "class_name": attr.string(default = "BuildConfig"),
        "package_name": attr.string(mandatory = True),
        "string_fields": attr.string_keyed_label_dict(
            providers = [StringFlagInfo],
            mandatory = True,
        ),
    },
    doc = "Generates a Java BuildConfig source file from string_flag build settings.",
)
