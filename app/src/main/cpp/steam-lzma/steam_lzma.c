#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <lzma.h>

#ifndef STEAM_LZMA_TEST
#include <jni.h>
#endif

/* One raw LZMA stream. The dictionary lives in this allocation, not on the Java heap. */
typedef struct SteamLzma {
    lzma_stream strm;
    int done;
} SteamLzma;

static uint32_t normalize_dict(uint32_t dict, int64_t uncomp) {
    if (dict < 4096u) dict = 4096u;
    dict = (dict + 15u) & ~15u;
    if (uncomp >= 0 && (uint64_t)uncomp < dict) {
        uint32_t capped = uncomp < 4096 ? 4096u : (uint32_t)uncomp;
        dict = (capped + 15u) & ~15u;
    }
    return dict;
}

static SteamLzma *steam_lzma_open(int lc, int lp, int pb, int dict_size,
                                   int64_t uncomp_size, int allow_eopm) {
    lzma_options_lzma opt;
    memset(&opt, 0, sizeof(opt));
    if (lzma_lzma_preset(&opt, 0)) return NULL;
    opt.dict_size = normalize_dict((uint32_t)dict_size, uncomp_size);
    opt.lc = (uint32_t)lc;
    opt.lp = (uint32_t)lp;
    opt.pb = (uint32_t)pb;
    opt.preset_dict = NULL;
    opt.preset_dict_size = 0;

    lzma_filter filters[2];
    if (uncomp_size >= 0) {
        filters[0].id = LZMA_FILTER_LZMA1EXT;
        opt.ext_flags = allow_eopm ? LZMA_LZMA1EXT_ALLOW_EOPM : 0;
        lzma_set_ext_size(opt, (uint64_t)uncomp_size);
    } else {
        filters[0].id = LZMA_FILTER_LZMA1;
    }
    filters[0].options = &opt;
    filters[1].id = LZMA_VLI_UNKNOWN;
    filters[1].options = NULL;

    SteamLzma *dec = calloc(1, sizeof(*dec));
    if (dec == NULL) return NULL;
    dec->strm = (lzma_stream)LZMA_STREAM_INIT;
    if (lzma_raw_decoder(&dec->strm, filters) != LZMA_OK) {
        free(dec);
        return NULL;
    }
    return dec;
}

/* produced >= 0, or -1 at the end, -2 corrupt, -3 truncated. */
static int steam_lzma_decode(SteamLzma *dec,
                              const uint8_t *in, size_t in_len, size_t *consumed,
                              uint8_t *out, size_t out_len, int finish) {
    *consumed = 0;
    if (dec->done) return -1;
    dec->strm.next_in = in;
    dec->strm.avail_in = in_len;
    dec->strm.next_out = out;
    dec->strm.avail_out = out_len;
    lzma_ret ret = lzma_code(&dec->strm, finish ? LZMA_FINISH : LZMA_RUN);
    *consumed = in_len - dec->strm.avail_in;
    size_t produced = out_len - dec->strm.avail_out;
    if (ret == LZMA_STREAM_END) {
        dec->done = 1;
        return produced == 0 ? -1 : (int)produced;
    }
    if (ret == LZMA_OK || (ret == LZMA_BUF_ERROR && produced > 0)) {
        return (int)produced;
    }
    if (ret == LZMA_BUF_ERROR && !finish && dec->strm.avail_in == 0) {
        return 0;
    }
    if (ret == LZMA_DATA_ERROR || ret == LZMA_BUF_ERROR || ret == LZMA_OPTIONS_ERROR
            || ret == LZMA_PROG_ERROR || ret == LZMA_MEM_ERROR) {
        return (finish && ret == LZMA_BUF_ERROR) ? -3 : -2;
    }
    return -2;
}

static void steam_lzma_close(SteamLzma *dec) {
    if (dec == NULL) return;
    lzma_end(&dec->strm);
    free(dec);
}

#ifndef STEAM_LZMA_TEST

static jlong pack(size_t consumed, int produced) {
    return ((jlong)consumed << 32) | (uint32_t)produced;
}

JNIEXPORT jlong JNICALL
Java_org_tukaani_xz_LZMAInputStream_nativeOpen(JNIEnv *env, jclass cls,
                                                jint lc, jint lp, jint pb, jint dict_size,
                                                jlong uncomp_size, jboolean allow_eopm) {
    (void)env;
    (void)cls;
    SteamLzma *dec = steam_lzma_open(lc, lp, pb, dict_size, uncomp_size, allow_eopm);
    return (jlong)dec;
}

JNIEXPORT jlong JNICALL
Java_org_tukaani_xz_LZMAInputStream_nativeDecode(JNIEnv *env, jclass cls, jlong handle,
                                                  jbyteArray in_arr, jint in_off, jint in_len,
                                                  jbyteArray out_arr, jint out_off, jint out_len,
                                                  jboolean finish) {
    (void)cls;
    /* Region copies only the bytes of this call. Pinning the caller's
       whole buffer would copy a megabyte on every compressed read. */
    enum { STEP = 32 * 1024 };
    SteamLzma *dec = (SteamLzma *)handle;
    if (dec == NULL || in_len < 0 || out_len < 0 || (size_t)in_len > STEP) return pack(0, -2);
    jbyte in_tmp[STEP];
    jbyte out_tmp[STEP];
    if (in_len > 0) {
        (*env)->GetByteArrayRegion(env, in_arr, in_off, in_len, in_tmp);
        if ((*env)->ExceptionCheck(env)) return pack(0, -2);
    }
    size_t consumed_total = 0;
    int produced_total = 0;
    while ((size_t)produced_total < (size_t)out_len) {
        size_t in_left = (size_t)in_len - consumed_total;
        size_t out_space = (size_t)out_len - (size_t)produced_total;
        if (out_space > STEP) out_space = STEP;
        size_t consumed = 0;
        int produced = steam_lzma_decode(
                dec, (uint8_t *)in_tmp + consumed_total, in_left, &consumed,
                (uint8_t *)out_tmp, out_space, finish && in_left == 0);
        consumed_total += consumed;
        if (produced > 0) {
            (*env)->SetByteArrayRegion(env, out_arr, out_off + produced_total, produced, out_tmp);
            if ((*env)->ExceptionCheck(env)) return pack(consumed_total, -2);
            produced_total += produced;
        }
        if (produced < 0) {
            return pack(consumed_total, produced_total > 0 ? produced_total : produced);
        }
        if (produced == 0 && consumed == 0) break;
    }
    return pack(consumed_total, produced_total);
}

JNIEXPORT void JNICALL
Java_org_tukaani_xz_LZMAInputStream_nativeClose(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    steam_lzma_close((SteamLzma *)handle);
}

#else

#include <stdio.h>

static int encode(int with_eopm, const uint8_t *in, size_t in_len, uint8_t *out, size_t *out_len) {
    lzma_options_lzma opt;
    memset(&opt, 0, sizeof(opt));
    if (lzma_lzma_preset(&opt, 1)) return -1;
    opt.dict_size = 65536;
    opt.lc = 3;
    opt.lp = 0;
    opt.pb = 2;
    opt.ext_flags = with_eopm ? LZMA_LZMA1EXT_ALLOW_EOPM : 0;
    lzma_set_ext_size(opt, in_len);
    lzma_filter filters[2];
    filters[0].id = LZMA_FILTER_LZMA1EXT;
    filters[0].options = &opt;
    filters[1].id = LZMA_VLI_UNKNOWN;
    filters[1].options = NULL;
    lzma_stream strm = LZMA_STREAM_INIT;
    if (lzma_raw_encoder(&strm, filters) != LZMA_OK) return -1;
    strm.next_in = in;
    strm.avail_in = in_len;
    strm.next_out = out;
    strm.avail_out = *out_len;
    lzma_ret ret = lzma_code(&strm, LZMA_FINISH);
    *out_len -= strm.avail_out;
    lzma_end(&strm);
    return ret == LZMA_STREAM_END ? 0 : -1;
}

static int roundtrip(const char *name, const uint8_t *plain, size_t plain_len,
                      int with_eopm, int64_t decode_size, int allow_eopm, size_t chunk) {
    size_t comp_cap = plain_len + plain_len / 2 + 4096;
    uint8_t *comp = malloc(comp_cap);
    uint8_t *out = malloc(plain_len + 1);
    if (comp == NULL || out == NULL) return -1;
    size_t comp_len = comp_cap;
    int failed = encode(with_eopm, plain, plain_len, comp, &comp_len);
    if (failed) {
        printf("FAIL %s encode\n", name);
        free(comp);
        free(out);
        return -1;
    }
    SteamLzma *dec = steam_lzma_open(3, 0, 2, 65536, decode_size, allow_eopm);
    if (dec == NULL) {
        printf("FAIL %s open\n", name);
        free(comp);
        free(out);
        return -1;
    }
    size_t in_pos = 0;
    size_t out_pos = 0;
    int guard = 0;
    while (out_pos < plain_len && guard++ < 10000000) {
        size_t in_n = comp_len - in_pos;
        if (in_n > chunk) in_n = chunk;
        int finish = in_pos + in_n >= comp_len;
        size_t consumed = 0;
        size_t out_n = plain_len - out_pos;
        if (out_n > chunk) out_n = chunk;
        int produced = steam_lzma_decode(dec, comp + in_pos, in_n, &consumed,
                                          out + out_pos, out_n, finish);
        in_pos += consumed;
        if (produced == -1) break;
        if (produced < 0) {
            printf("FAIL %s decode %d at %zu/%zu\n", name, produced, out_pos, plain_len);
            steam_lzma_close(dec);
            free(comp);
            free(out);
            return -1;
        }
        out_pos += (size_t)produced;
        if (produced == 0 && consumed == 0) {
            printf("FAIL %s stall\n", name);
            steam_lzma_close(dec);
            free(comp);
            free(out);
            return -1;
        }
    }
    int mismatch = out_pos != plain_len || memcmp(plain, out, plain_len) != 0;
    steam_lzma_close(dec);
    free(comp);
    free(out);
    if (mismatch) {
        printf("FAIL %s bytes %zu expected %zu\n", name, out_pos, plain_len);
        return -1;
    }
    printf("ok %s (%zu -> compressed, chunk %zu)\n", name, plain_len, chunk);
    return 0;
}

int main(void) {
    enum { N = 200000 };
    uint8_t *plain = malloc(N);
    uint32_t rng = 1;
    for (int i = 0; i < N; i++) {
        if (i % 17 == 0) plain[i] = 0;
        else {
            rng = rng * 1664525u + 1013904223u;
            plain[i] = (uint8_t)(rng >> 24);
        }
    }
    int failed = 0;
    failed |= roundtrip("no-marker-small", plain, 100, 0, 100, 0, 1);
    failed |= roundtrip("no-marker-mid", plain, 50000, 0, 50000, 0, 64);
    failed |= roundtrip("no-marker-big", plain, N, 0, N, 0, 1024);
    failed |= roundtrip("marker-known", plain, 80000, 1, 80000, 1, 128);
    failed |= roundtrip("marker-unknown", plain, 80000, 1, -1, 0, 4096);
    free(plain);
    if (failed) return 1;
    printf("all ok\n");
    return 0;
}

#endif
