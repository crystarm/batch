"""Import the header-only Boost libraries used by merkle-service."""

def _boost_version(ctx, header):
    prefix = "#define BOOST_VERSION "
    for line in ctx.read(header).splitlines():
        if line.startswith(prefix):
            return int(line[len(prefix):].strip())
    fail("BOOST_VERSION not found in %s" % header)

def _local_boost_impl(ctx):
    boost = ctx.path(ctx.getenv("BOOST_INCLUDEDIR", "/usr/include")).get_child("boost")
    version = boost.get_child("version.hpp")
    if not version.exists or _boost_version(ctx, version) < 108100:
        fail("Boost 1.81+ required. Check %s or set BOOST_INCLUDEDIR." % version)

    ctx.symlink(boost, "include/boost")
    ctx.symlink(Label("//merkle-service:boost.BUILD.bazel"), "BUILD.bazel")

local_boost = repository_rule(
    implementation = _local_boost_impl,
    configure = True,
    local = True,
)
