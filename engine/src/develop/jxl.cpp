#include "develop/jxl.h"

#include <jxl/color_encoding.h>
#include <jxl/encode.h>
#include <jxl/thread_parallel_runner.h>

#include <algorithm>
#include <memory>

#include "util/activity.h"
#include "util/parallel.h"

namespace nlg::develop {

bool encode_jxl(const uint16_t* rgb, int w, int h, const JxlOptions& opt, std::vector<uint8_t>& out, std::string& error) {
    out.clear();
    std::unique_ptr<JxlEncoder, decltype(&JxlEncoderDestroy)> enc(JxlEncoderCreate(nullptr), JxlEncoderDestroy);
    if (!enc) return error = "JPEG XL: no encoder", false;
    // Threads like parallel_rows (docs/38 §13): at most worker_count(), two fewer while the viewfinder is running. The
    // threads inherit the low priority of the calling development thread (ScopedLowPriority).
    const int reserve = activity::viewfinder_active() ? detail::kReserveForViewfinder : 0;
    const size_t threads = size_t(std::max(1, std::min(int(JxlThreadParallelRunnerDefaultNumWorkerThreads()),
                                                        worker_count()) - reserve));
    std::unique_ptr<void, decltype(&JxlThreadParallelRunnerDestroy)> runner(
        JxlThreadParallelRunnerCreate(nullptr, threads), JxlThreadParallelRunnerDestroy);
    if (!runner || JxlEncoderSetParallelRunner(enc.get(), JxlThreadParallelRunner, runner.get()) != JXL_ENC_SUCCESS)
        return error = "JPEG XL: threads", false;
    // Container so the app can attach EXIF and XMP as boxes
    if (JxlEncoderUseContainer(enc.get(), JXL_TRUE) != JXL_ENC_SUCCESS) return error = "JPEG XL: container", false;

    JxlBasicInfo info;
    JxlEncoderInitBasicInfo(&info);
    info.xsize = uint32_t(w);
    info.ysize = uint32_t(h);
    info.bits_per_sample = 16;
    info.num_color_channels = 3;
    info.uses_original_profile = JXL_FALSE;  // lossy in XYB
    if (JxlEncoderSetBasicInfo(enc.get(), &info) != JXL_ENC_SUCCESS) return error = "JPEG XL: BasicInfo", false;

    JxlColorEncoding color;
    JxlColorEncodingSetToSRGB(&color, JXL_FALSE);
    if (opt.display_p3) color.primaries = JXL_PRIMARIES_P3;  // D65, sRGB tone curve: Display P3
    if (JxlEncoderSetColorEncoding(enc.get(), &color) != JXL_ENC_SUCCESS) return error = "JPEG XL: color space", false;

    JxlEncoderFrameSettings* fs = JxlEncoderFrameSettingsCreate(enc.get(), nullptr);
    if (!fs) return error = "JPEG XL: frame settings", false;
    JxlEncoderSetFrameDistance(fs, JxlEncoderDistanceFromQuality(float(std::clamp(opt.quality, 0, 100))));
    JxlEncoderFrameSettingsSetOption(fs, JXL_ENC_FRAME_SETTING_EFFORT, std::clamp(opt.effort, 1, 9));

    const JxlPixelFormat fmt{3, JXL_TYPE_UINT16, JXL_NATIVE_ENDIAN, 0};
    if (JxlEncoderAddImageFrame(fs, &fmt, rgb, size_t(w) * h * 3 * sizeof(uint16_t)) != JXL_ENC_SUCCESS)
        return error = "JPEG XL: image", false;
    JxlEncoderCloseInput(enc.get());

    out.resize(size_t(w) * h / 4 + 4096);
    uint8_t* next = out.data();
    size_t avail = out.size();
    JxlEncoderStatus st;
    while ((st = JxlEncoderProcessOutput(enc.get(), &next, &avail)) == JXL_ENC_NEED_MORE_OUTPUT) {
        const size_t used = size_t(next - out.data());
        out.resize(out.size() * 2);
        next = out.data() + used;
        avail = out.size() - used;
    }
    if (st != JXL_ENC_SUCCESS) return out.clear(), error = "JPEG XL: encoding failed", false;
    out.resize(size_t(next - out.data()));
    return true;
}

}  // namespace nlg::develop
