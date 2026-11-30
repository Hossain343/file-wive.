#ifndef VOXLOCAL_ENGINE_H
#define VOXLOCAL_ENGINE_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef struct VoxEngine VoxEngine;
VoxEngine *vox_engine_new(uint16_t port);
void vox_engine_free(VoxEngine *engine);
int32_t vox_engine_add_peer(VoxEngine *engine, const char *ip_port);
int32_t vox_engine_remove_peer(VoxEngine *engine, const char *ip_port);
void vox_engine_set_muted(VoxEngine *engine, int32_t muted);
int32_t vox_engine_send_pcm(VoxEngine *engine, const int16_t *samples, size_t sample_count);
size_t vox_engine_receive_pcm(VoxEngine *engine, int16_t *output, size_t capacity);
char *vox_engine_stats(VoxEngine *engine);
void vox_string_free(char *value);

#ifdef __cplusplus
}
#endif
#endif
