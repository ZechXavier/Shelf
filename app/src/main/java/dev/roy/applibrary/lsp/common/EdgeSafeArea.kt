package dev.roy.applibrary.lsp.common

/** Intersect actual screen-space workspace/decor bounds after preserving system gesture belts.
 * If an OEM reports no navigation inset, keep a conservative lower exclusion instead of
 * interpreting the entire screen as Shelf input. These are gesture bounds, not layout insets. */
internal object EdgeSafeArea {
    fun intersect(decor: TerminalGesture.Bounds, workspace: TerminalGesture.Bounds,
                  left: Int, top: Int, right: Int, bottom: Int, density: Float): TerminalGesture.Bounds? {
        if (!decor.valid() || !workspace.valid() || left < 0 || top < 0 || right < 0 || bottom < 0 ||
            !density.isFinite() || density <= 0f) return null
        val bounds = TerminalGesture.Bounds(
            maxOf(workspace.left, decor.left + left), maxOf(workspace.top, decor.top + top),
            minOf(workspace.right, decor.right - right),
            minOf(workspace.bottom, decor.bottom - maxOf(bottom.toFloat(), 48f * density)),
        )
        return bounds.takeIf { it.valid() }
    }
}
