#include "ktx.h"

#include <mutex>

#include "basis/transcoder/basisu_transcoder.h"

bool readKtx(const uint8_t* file, size_t size, std::vector<uint8_t>& rgba, uint32_t& width, uint32_t& height) {
  static std::once_flag ready;
  std::call_once(ready, basist::basisu_transcoder_init);
  if (size > 64u << 20) return false;
  basist::ktx2_transcoder ktx;
  if (!ktx.init(file, static_cast<uint32_t>(size)) || ktx.is_hdr()) return false;
  width = ktx.get_width();
  height = ktx.get_height();
  if (width == 0 || height == 0 || width > 4096 || height > 4096 || !ktx.start_transcoding()) return false;
  rgba.resize(static_cast<size_t>(width) * height * 4);
  return ktx.transcode_image_level(0, 0, 0, rgba.data(), width * height, basist::transcoder_texture_format::cTFRGBA32);
}
