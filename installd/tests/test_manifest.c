#include "check.h"
#include "manifest.h"

#define H "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

static int parse(const char *json, struct manifest *m) { return parse_manifest(json, strlen(json), m); }

#define FILE_(name, role) "{\"name\":\"" name "\",\"role\":\"" role "\",\"size\":10,\"sha256\":\"" H "\"}"
#define IMAGE(name, role) \
	"{\"name\":\"" name "\",\"role\":\"" role "\",\"size\":10,\"sha256\":\"" H "\",\"image_size\":20,\"image_sha256\":\"" H "\"}"

static void an_update_may_carry_the_bootloader(void)
{
	struct manifest m;
	CHECK(!parse("{\"format\":1,\"type\":\"update\",\"version\":\"1\",\"build\":\"7\",\"flavor\":\"none\",\"files\":["
		     FILE_("kernel", "kernel") "," FILE_("initrd.img", "initrd") "," IMAGE("system.img.zst", "system") ","
		     FILE_("bootloader.tar", "bootloader") "]}", &m));
	CHECK(m.count == 4 && find_manifest_file(&m, "bootloader") != NULL);
	CHECK(!find_manifest_file(&m, "bootloader")->is_image);
}

static void an_update_without_a_system_is_still_refused(void)
{
	struct manifest m;
	CHECK(parse("{\"format\":1,\"type\":\"update\",\"version\":\"1\",\"build\":\"7\",\"flavor\":\"none\",\"files\":["
		    FILE_("kernel", "kernel") "," FILE_("initrd.img", "initrd") "," FILE_("bootloader.tar", "bootloader") "]}", &m));
}

static void a_patch_may_be_only_the_bootloader(void)
{
	struct manifest m;
	CHECK(!parse("{\"format\":1,\"type\":\"patch\",\"version\":\"1\",\"build\":\"7\",\"name\":\"boot-refresh\",\"files\":["
		     FILE_("bootloader.tar", "bootloader") "]}", &m));
	CHECK(m.count == 1);
}

static void the_role_cannot_repeat(void)
{
	struct manifest m;
	CHECK(parse("{\"format\":1,\"type\":\"patch\",\"version\":\"1\",\"build\":\"7\",\"name\":\"x\",\"files\":["
		    FILE_("a.tar", "bootloader") "," FILE_("b.tar", "bootloader") "]}", &m));
}

int main(void)
{
	RUN(an_update_may_carry_the_bootloader);
	RUN(an_update_without_a_system_is_still_refused);
	RUN(a_patch_may_be_only_the_bootloader);
	RUN(the_role_cannot_repeat);
	return CHECK_DONE();
}
