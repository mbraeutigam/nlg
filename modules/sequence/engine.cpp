// Uniforms of the frame sequence (modules/sequence/stage.glsl): [0] = (on, kind, slit, reverse), [1] = (upright x axis of
// the crop, 1 = show the single frame in the cells), [2] = (upright y axis of the crop, kind 4: factor of the longer
// exposure in low light). On with interval_s > 0 and the multiple exposure not selected (its partial exposures are not
// frames of a burst). The same values drive the fold of the burst (OffscreenRenderer::add_exposure,
// MultiExposure::record_fold). The EXIF orientation comes from the input haze.orientation, which the app sets in the
// development and the viewfinder. Same as modules/sequence/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/plate.h"
#include "film/tables.h"

namespace nlg::preview {

// Right axis of the upright photo: x in the upright crop = out[0] · p.x + out[1] · p.y + out[2] (counterpart of up_axis)
static void sequence_right_axis(const ModuleFrame& frame, int orientation, float out[3]) {
    const float fw = std::clamp(frame.frame_w, 1e-3f, 1.0f), fh = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    float cx = 1.0f / fw, cy = 0.0f, c = 0.5f - 0.5f / fw;
    if (orientation == 3) cx = -1.0f / fw, cy = 0.0f, c = 0.5f + 0.5f / fw;
    else if (orientation == 6) cx = 0.0f, cy = -1.0f / fh, c = 0.5f + 0.5f / fh;  // right of the photo at the top
    else if (orientation == 8) cx = 0.0f, cy = 1.0f / fh, c = 0.5f - 0.5f / fh;   // right of the photo at the bottom
    out[0] = cx;
    out[1] = cy;
    out[2] = c;
}

void pack_sequence(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    if (!(s.sequence_interval_s > 0.0f) || frame.tables->modules[kModule_multi_exposure].selected) return;
    const float kind = std::floor(std::clamp(s.sequence_kind, kMin_sequence_kind, kMax_sequence_kind) + 0.5f);
    const int o = static_cast<int>(std::lround(frame.inputs[kModule_haze].v[kInput_haze_orientation]));
    v[0][0] = 1.0f;
    v[0][1] = kind;
    v[0][2] = std::clamp(s.sequence_slit, kMin_sequence_slit, kMax_sequence_slit);
    v[0][3] = s.sequence_reverse > 0.5f ? 1.0f : 0.0f;
    sequence_right_axis(frame, o, v[1]);
    v[1][3] = kind > 2.5f && !(frame.inputs[kModule_sequence].v[kInput_sequence_folded] > 0.5f) ? 1.0f : 0.0f;
    up_axis(frame, o, v[2]);
    if (kind > 3.5f)
        v[2][3] = plate_auto_exposure(s.sequence_auto_exposure, frame.inputs[kModule_sequence].v[kInput_sequence_dim_ev]);
}

}  // namespace nlg::preview
