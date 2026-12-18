/* Creation time: 2026-10-08 14:30:00 (UTC+8).
 * Compile the pinned libbluray translation unit here to use its cached NAV/CLPI
 * index without moving a live reader or exporting private library structures.
 * The upstream source retains its LGPL-2.1-or-later copyright and license.
 */
#include "libbluray/bluray.c"
#include "libbluray/bdnav/clpi_data.h"
#include <jni.h>
#include <stdarg.h>

typedef struct {
    JNIEnv *env;
    jobject source;
    jmethodID read;
    BLURAY *bd;
    BLURAY_TITLE_INFO *info;
} IsoContext;

static void fail(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass error = (*env)->FindClass(env, "java/io/IOException");
    if (error) { (*env)->ThrowNew(env, error, message); (*env)->DeleteLocalRef(env, error); }
}

static int read_blocks(void *opaque, void *buffer, int lba, int blocks) {
    IsoContext *ctx = opaque;
    JNIEnv *env = ctx->env;
    if ((*env)->ExceptionCheck(env) || lba < 0 || blocks <= 0) return 0;
    jobject target = (*env)->NewDirectByteBuffer(env, buffer, (jlong)blocks * 2048);
    if (!target) return 0;
    jint result = (*env)->CallIntMethod(env, ctx->source, ctx->read, (jlong)lba, (jint)blocks, target);
    (*env)->DeleteLocalRef(env, target);
    return (*env)->ExceptionCheck(env) ? 0 : result;
}

static void close_context(JNIEnv *env, IsoContext *ctx) {
    if (!ctx) return;
    if (ctx->info) bd_free_title_info(ctx->info);
    if (ctx->bd) bd_close(ctx->bd);
    if (ctx->source) (*env)->DeleteGlobalRef(env, ctx->source);
    free(ctx);
}

JNIEXPORT jlong JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeOpen(JNIEnv *env, jobject self) {
    IsoContext *ctx = calloc(1, sizeof(*ctx));
    if (!ctx) { fail(env, "Blu-ray allocation failed"); return 0; }
    ctx->env = env;
    ctx->source = (*env)->NewGlobalRef(env, self);
    jclass cls = (*env)->GetObjectClass(env, self);
    ctx->read = (*env)->GetMethodID(env, cls, "readBlocks", "(JILjava/nio/ByteBuffer;)I");
    (*env)->DeleteLocalRef(env, cls);
    if (!ctx->source || !ctx->read || !(ctx->bd = bd_init()) || !bd_open_stream(ctx->bd, ctx, read_blocks)) {
        fail(env, "Blu-ray UDF image could not be opened"); close_context(env, ctx); return 0;
    }
    const BLURAY_DISC_INFO *disc = bd_get_disc_info(ctx->bd);
    if (!disc || !disc->bluray_detected || disc->aacs_detected || disc->bdplus_detected) {
        fail(env, "Only unencrypted Blu-ray UDF images are supported"); close_context(env, ctx); return 0;
    }
    uint32_t titles = bd_get_titles(ctx->bd, TITLES_RELEVANT, 0);
    int main = bd_get_main_title(ctx->bd);
    if (!titles || main < 0 || !bd_select_title(ctx->bd, (uint32_t)main) ||
        !(ctx->info = bd_get_title_info(ctx->bd, (uint32_t)main, 0))) {
        fail(env, "Blu-ray main playlist could not be selected"); close_context(env, ctx); return 0;
    }
    if (ctx->info->clip_count == 0 || ctx->info->clip_count > 1024 || ctx->info->chapter_count > 4096) {
        fail(env, "Blu-ray playlist exceeds metadata bounds"); close_context(env, ctx); return 0;
    }
    for (uint32_t i = 0; i < ctx->info->clip_count; i++) {
        const NAV_CLIP *clip = &ctx->bd->title->clip_list.clip[i];
        if (!clip->cl || !clip->cl->cpi.num_stream_pid || clip->end_pkt <= clip->start_pkt) {
            fail(env, "Blu-ray clip has no usable CLPI index"); close_context(env, ctx); return 0;
        }
    }
    if ((*env)->ExceptionCheck(env)) { close_context(env, ctx); return 0; }
    return (jlong)(intptr_t)ctx;
}

static int append(char *buffer, size_t capacity, size_t *used, const char *format, ...) {
    va_list args;
    va_start(args, format);
    int count = vsnprintf(buffer + *used, capacity - *used, format, args);
    va_end(args);
    if (count < 0 || (size_t)count >= capacity - *used) return 0;
    *used += (size_t)count;
    return 1;
}

JNIEXPORT jstring JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeTitle(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    IsoContext *ctx = (IsoContext *)(intptr_t)handle;
    const BLURAY_TITLE_INFO *info = ctx->info;
    const size_t capacity = 1024 * 1024;
    char *json = malloc(capacity);
    if (!json) { fail(env, "Blu-ray metadata allocation failed"); return NULL; }
    size_t used = 0;
    int ok = append(json, capacity, &used, "{\"playlist\":%u,\"duration90k\":%llu,\"clips\":[", info->playlist, (unsigned long long)info->duration);
    for (uint32_t i = 0; ok && i < info->clip_count; i++) {
        const BLURAY_CLIP_INFO *clip = &info->clips[i];
        const NAV_CLIP *nav = &ctx->bd->title->clip_list.clip[i];
        ok = append(json, capacity, &used, "%s{\"id\":\"%.5s\",\"in90k\":%llu,\"out90k\":%llu,\"startPacket\":%u,\"endPacket\":%u,\"streams\":[",
            i ? "," : "", clip->clip_id, (unsigned long long)clip->in_time, (unsigned long long)clip->out_time, nav->start_pkt, nav->end_pkt);
        const BLURAY_STREAM_INFO *groups[] = {clip->video_streams, clip->audio_streams, clip->pg_streams};
        const unsigned counts[] = {clip->video_stream_count, clip->audio_stream_count, clip->pg_stream_count};
        const int types[] = {2, 1, 3}; // Media3 TRACK_TYPE_VIDEO/AUDIO/TEXT.
        int first = 1;
        for (int g = 0; ok && g < 3; g++) {
            for (unsigned s = 0; ok && s < counts[g]; s++) {
                const BLURAY_STREAM_INFO *stream = &groups[g][s];
                // Blu-ray language codes and clip ids are restricted to ASCII by the format.
                char lang[4] = {0};
                for (int c = 0; c < 3 && stream->lang[c]; c++)
                    lang[c] = (stream->lang[c] >= 'a' && stream->lang[c] <= 'z') ? stream->lang[c] : ' ';
                ok = append(json, capacity, &used, "%s{\"pid\":%u,\"type\":%d,\"ordinal\":%u,\"language\":\"%s\"}",
                    first ? "" : ",", stream->pid, types[g], s, lang);
                first = 0;
            }
        }
        if (ok) ok = append(json, capacity, &used, "]}");
    }
    if (ok) ok = append(json, capacity, &used, "],\"chapters90k\":[");
    for (uint32_t i = 0; ok && i < info->chapter_count; i++)
        ok = append(json, capacity, &used, "%s%llu", i ? "," : "", (unsigned long long)info->chapters[i].start);
    if (ok) ok = append(json, capacity, &used, "]}");
    jstring result = ok ? (*env)->NewStringUTF(env, json) : NULL;
    free(json);
    if (!ok) fail(env, "Blu-ray metadata exceeds 1 MiB");
    return result;
}

JNIEXPORT jlong JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeOpenFile(JNIEnv *env, jobject self, jlong handle, jint index) {
    (void)self;
    IsoContext *ctx = (IsoContext *)(intptr_t)handle;
    ctx->env = env;
    if (index < 0 || (uint32_t)index >= ctx->info->clip_count) { fail(env, "Invalid Blu-ray clip index"); return 0; }
    char path[64];
    snprintf(path, sizeof(path), "BDMV/STREAM/%.5s.m2ts", ctx->info->clips[index].clip_id);
    BD_FILE_H *file = bd_open_file_dec(ctx->bd, path);
    if (!file) fail(env, "Blu-ray playlist clip could not be opened");
    if ((*env)->ExceptionCheck(env) && file) { file->close(file); return 0; }
    return (jlong)(intptr_t)file;
}

JNIEXPORT jint JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeReadFile(JNIEnv *env, jobject self, jlong handle, jlong fileHandle, jlong position, jobject target, jint length) {
    (void)self;
    IsoContext *ctx = (IsoContext *)(intptr_t)handle;
    ctx->env = env;
    BD_FILE_H *file = (BD_FILE_H *)(intptr_t)fileHandle;
    void *bytes = (*env)->GetDirectBufferAddress(env, target);
    if (!bytes || length < 0 || (*env)->GetDirectBufferCapacity(env, target) < length || position < 0) {
        fail(env, "Invalid Blu-ray read buffer"); return -1;
    }
    if (file->tell(file) != position && file->seek(file, position, SEEK_SET) != position) {
        fail(env, "Blu-ray clip seek failed"); return -1;
    }
    int64_t count = file->read(file, bytes, length);
    if (count < 0) fail(env, "Blu-ray clip read failed");
    return (jint)count;
}

JNIEXPORT void JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeCloseFile(JNIEnv *env, jobject self, jlong fileHandle) {
    (void)env; (void)self;
    BD_FILE_H *file = (BD_FILE_H *)(intptr_t)fileHandle;
    if (file) file->close(file);
}

JNIEXPORT jlongArray JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeSeekPoint(JNIEnv *env, jobject self, jlong handle, jint index, jlong timeUs) {
    (void)self;
    IsoContext *ctx = (IsoContext *)(intptr_t)handle;
    if (index < 0 || (uint32_t)index >= ctx->info->clip_count || timeUs < 0) { fail(env, "Invalid Blu-ray seek"); return NULL; }
    const NAV_CLIP *clip = &ctx->bd->title->clip_list.clip[index];
    uint32_t packet = 0, actualPacket = 0, tick = 0;
    nav_clip_time_search(clip, (uint32_t)((uint64_t)timeUs * 45000 / 1000000), &packet, NULL);
    nav_clip_packet_search(clip, packet, &actualPacket, &tick);
    jlong points[2] = {((jlong)packet - clip->start_pkt) * 188, (jlong)tick * 1000000 / 45000};
    jlongArray result = (*env)->NewLongArray(env, 2);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, 2, points);
    return result;
}

JNIEXPORT void JNICALL Java_com_vplay_android_playback_BlurayIsoSession_nativeClose(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    close_context(env, (IsoContext *)(intptr_t)handle);
}
