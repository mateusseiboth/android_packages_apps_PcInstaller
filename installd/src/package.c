#include "package.h"

#include <stdlib.h>
#include <string.h>

#include "pkgsig.h"

#define SIG_MAX_BYTES 4096
#define CHUNK (1024 * 1024)

/* A small member read whole; -1 when it is not the expected one or is too large. */
static int load_member(struct package *p, const char *name, size_t max, unsigned char **data, size_t *len)
{
	struct tar_member m;
	if (read_tar_member(&p->tar, &m) || strcmp(m.name, name) || !m.size || m.size > max)
		return -1;
	*data = malloc((size_t)m.size + 1);
	if (!*data || read_tar_data(&p->tar, *data, (size_t)m.size) != (ssize_t)m.size) {
		free(*data);
		*data = NULL;
		return -1;
	}
	(*data)[m.size] = 0;
	*len = (size_t)m.size;
	return 0;
}

static const char *const SIGNATURE_ERRORS[] = {
	[SIGNATURE_GOOD] = NULL,
	[SIGNATURE_BAD] = "bad_signature",
	[SIGNATURE_NO_KEY] = "no_certificate",
};

/* The builder's key first; the developer's only when that one does not verify it. */
static const char *check_signature(struct package *p, const struct trusted_keys *keys)
{
	unsigned char *sig = NULL;
	size_t sig_len = 0;
	if (load_member(p, "manifest.sig", SIG_MAX_BYTES, &sig, &sig_len))
		return "bad_package";
	enum signature_result r = verify_signature(keys->official, keys->official_len, p->json, p->json_len, sig, sig_len);
	p->is_developer_signed = r != SIGNATURE_GOOD && keys->developer &&
				 verify_signature(keys->developer, keys->developer_len, p->json, p->json_len, sig, sig_len) ==
					 SIGNATURE_GOOD;
	free(sig);
	return p->is_developer_signed ? NULL : SIGNATURE_ERRORS[r];
}

/* The developer's key signs test patches only: never a whole system, and never the ESP's loaders (shim, GRUB and the
 * enrolled key stay the project's). The mark pc-installd writes into patches/NAME.json cannot come from the package
 * (it would hide a test patch from "turn off developer mode"). */
static const char *check_developer_rules(const struct package *p)
{
	if (p->manifest.has_developer_mark)
		return "bad_package";
	if (!p->is_developer_signed)
		return NULL;
	return strcmp(p->manifest.type, "patch") || find_manifest_file(&p->manifest, "bootloader") ? "bad_signature" : NULL;
}

const char *open_package_trusting(struct package *p, int fd, const struct trusted_keys *keys)
{
	*p = (struct package){ 0 };
	open_tar(&p->tar, fd);
	if (load_member(p, "manifest.json", MANIFEST_MAX_BYTES, (unsigned char **)&p->json, &p->json_len) ||
	    strlen(p->json) != p->json_len)
		return "bad_package";
	const char *error = check_signature(p, keys);
	if (error)
		return error;
	return parse_manifest(p->json, p->json_len, &p->manifest) ? "bad_package" : check_developer_rules(p);
}

const char *open_package(struct package *p, int fd, const unsigned char *cert, size_t cert_len)
{
	const struct trusted_keys keys = { cert, cert_len, NULL, 0 };
	return open_package_trusting(p, fd, &keys);
}

/* ---- the listed files ----------------------------------------------------------------- */

static const char *stream_member(struct package *p, member_sink sink, void *ctx, char hex[SHA256_HEX])
{
	struct sha256_stream hash = { 0 };
	unsigned char *buf = malloc(CHUNK);
	const char *error = !buf || open_sha256_stream(&hash) ? "io" : NULL;
	ssize_t n = 0;
	while (!error && (n = read_tar_data(&p->tar, buf, CHUNK)) > 0)
		if (update_sha256_stream(&hash, buf, (size_t)n) || (sink && sink(ctx, buf, (size_t)n)))
			error = "io";
	error = error ? error : n < 0 ? "bad_package" : NULL;
	if (!error && finish_sha256_stream(&hash, hex))
		error = "io";
	close_sha256_stream(&hash);
	free(buf);
	return error;
}

const char *read_package_member(struct package *p, const struct manifest_file **file, member_sink sink, void *ctx)
{
	struct tar_member m;
	char hex[SHA256_HEX];
	if (p->next >= p->manifest.count)
		return "bad_package";
	*file = &p->manifest.files[p->next++];
	if (read_tar_member(&p->tar, &m) || strcmp(m.name, (*file)->name) || m.size != (*file)->size)
		return "bad_package";
	const char *error = stream_member(p, sink, ctx, hex);
	if (error)
		return error;
	return strcmp(hex, (*file)->sha256) ? "bad_package" : NULL;
}

const char *finish_package(struct package *p)
{
	struct tar_member m;
	return p->next == p->manifest.count && read_tar_member(&p->tar, &m) == 1 ? NULL : "bad_package";
}

void close_package(struct package *p)
{
	free(p->json);
	p->json = NULL;
}

unsigned long long measure_package(const struct manifest *m)
{
	unsigned long long total = 0;
	for (int i = 0; i < m->count; i++)
		total += m->files[i].is_image ? m->files[i].image_size : m->files[i].size;
	return total;
}
