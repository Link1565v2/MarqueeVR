#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

// Reads a KTX2 picture of the Basis Universal kind into [rgba], the top row first. False when it can't be read.
bool readKtx(const uint8_t* file, size_t size, std::vector<uint8_t>& rgba, uint32_t& width, uint32_t& height);
