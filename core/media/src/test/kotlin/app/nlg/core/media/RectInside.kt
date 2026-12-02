package app.nlg.core.media

/** Does the rectangle lie within [o] up to [eps]? Only for the layout tests. */
internal fun ContactSheetLayout.Rect.inside(o: ContactSheetLayout.Rect, eps: Float = 0.5f) =
    left >= o.left - eps && top >= o.top - eps && right <= o.right + eps && bottom <= o.bottom + eps
