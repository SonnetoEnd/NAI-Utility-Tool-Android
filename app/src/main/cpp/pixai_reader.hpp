// Loaded only in the private tagger process, only for hash-verified PixAI v0.9.
// The offsets in the MNN execution plan describe a virtual external weight file.
#include <unistd.h>
#include <cerrno>
#include <algorithm>
#include <vector>
namespace pixai {
struct Range { int offset, bytes, source, rows, cols; };
static constexpr Range index[] = {
#include "pixai_ranges.inc"
};
static bool readBytes(int fd, void* dst, int size, int offset) {
    while (size > 0) {
        ssize_t n = pread(fd, dst, size, offset);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        size -= n;
        dst = static_cast<char*>(dst) + n;
        offset += n;
    }
    return true;
}
static bool read(int fd, size_t offset, char* dst, int64_t bytes) {
    for (auto& part : index) {
        if (part.offset != offset) continue;
        if (part.bytes != bytes) return false;
        if (part.source < 0) {
            memset(dst, 0, bytes);
            return true;
        }
        if (!part.rows) return readBytes(fd,dst,part.bytes,part.source);
        // Transpose an ONNX MatMul kernel in stripes with < 0.7 MiB scratch.
        constexpr int block = 64;
        std::vector<uint32_t> stripe(block*part.cols);
        auto out = reinterpret_cast<uint32_t*>(dst);
        for (int r=0; r<part.rows; r+=block) {
            int count=std::min(block,part.rows-r);
            if (!readBytes(fd,stripe.data(),count*part.cols*4,part.source+r*part.cols*4)) return false;
            for (int c=0;c<part.cols;++c)
                for (int i=0;i<count;++i)
                    out[c*part.rows+r+i]=stripe[i*part.cols+c];
        }
        return true;
    }
    return false;
}
}

