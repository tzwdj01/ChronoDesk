package com.chronodesk.app.ui.adaptive

import androidx.compose.runtime.compositionLocalOf
import kotlin.math.min

/**
 * 屏幕形态分级：覆盖折叠屏外屏（竖/横）、内屏类方大屏、半折悬停与直板机横/竖屏。
 */
enum class ChronoScreenFormFactor {
    /** 窄竖屏（如 vivo X Fold3 外屏竖握 361×846dp、直板手机竖屏） */
    OUTER_PORTRAIT,
    /** 宽扁横屏（如 vivo X Fold3 外屏横握 846×361dp、小米 6 / 小米 11 横屏） */
    COMPACT_LANDSCAPE,
    /** 类方形展开大屏（如 vivo X Fold3 内屏 677×763dp / 763×677dp、平板） */
    INNER_SQUARE,
    /** 水平铰链半折悬停桌面支架态（Tabletop） */
    TABLETOP
}

/**
 * 来自 Jetpack WindowManager FoldingFeature 的折叠铰链姿态快照。
 */
data class HingePosture(
    val isHalfOpenedHorizontal: Boolean = false,
    val isHalfOpenedVertical: Boolean = false,
    val hingeBoundsTopPx: Int = 0,
    val hingeBoundsBottomPx: Int = 0,
    val hingeBoundsLeftPx: Int = 0,
    val hingeBoundsRightPx: Int = 0
)

/**
 * 当前窗口的自适应布局描述，供首页、扩展页、特斯拉页、长桥页与设置弹窗统一消费。
 */
data class ChronoWindowLayoutInfo(
    val formFactor: ChronoScreenFormFactor,
    val widthDp: Float,
    val heightDp: Float,
    val isCompactHeight: Boolean,
    val isCompactWidth: Boolean,
    val isFoldableInner: Boolean,
    val isTabletop: Boolean,
    val topPaneHeightDp: Float? = null,
    val hingeGapDp: Float = 0f
) {
    val isPortraitStack: Boolean
        get() = formFactor == ChronoScreenFormFactor.OUTER_PORTRAIT

    val isInnerDashboard: Boolean
        get() = formFactor == ChronoScreenFormFactor.INNER_SQUARE || formFactor == ChronoScreenFormFactor.TABLETOP
}

val LocalChronoWindowLayout = compositionLocalOf {
    ChronoWindowLayoutInfo(
        formFactor = ChronoScreenFormFactor.COMPACT_LANDSCAPE,
        widthDp = 800f,
        heightDp = 400f,
        isCompactHeight = false,
        isCompactWidth = false,
        isFoldableInner = false,
        isTabletop = false
    )
}

/**
 * 纯函数窗口形态分类器：
 * 1. 水平半折悬停（Tabletop）优先按真实铰链坐标上下分区；
 * 2. 短边 >= 560dp 识别为折叠屏内屏 / 平板类方大屏（如 vivo X Fold3 内屏 677×763dp / 763×677dp）；
 * 3. 短边 < 560dp 且高大于宽识别为外屏竖屏 / 手机竖屏（如 vivo X Fold3 外屏 361×846dp）；
 * 4. 其余归类为宽扁横屏（外屏横握 846×361dp、小米 6 640×360dp、小米 11 914×411dp）。
 */
fun resolveChronoWindowLayout(
    widthDp: Float,
    heightDp: Float,
    hingePosture: HingePosture = HingePosture(),
    density: Float = 1f
): ChronoWindowLayoutInfo {
    val safeW = widthDp.coerceAtLeast(1f)
    val safeH = heightDp.coerceAtLeast(1f)
    val safeDensity = density.coerceAtLeast(0.5f)
    val shortestSide = min(safeW, safeH)

    if (hingePosture.isHalfOpenedHorizontal && shortestSide >= 520f && hingePosture.hingeBoundsTopPx > 0) {
        val rawTopDp = hingePosture.hingeBoundsTopPx / safeDensity
        val rawBottomDp = hingePosture.hingeBoundsBottomPx / safeDensity
        val topPaneDp = rawTopDp.coerceIn(safeH * 0.32f, safeH * 0.62f)
        val gapDp = (rawBottomDp - rawTopDp).coerceIn(12f, 40f)
        return ChronoWindowLayoutInfo(
            formFactor = ChronoScreenFormFactor.TABLETOP,
            widthDp = safeW,
            heightDp = safeH,
            isCompactHeight = false,
            isCompactWidth = false,
            isFoldableInner = true,
            isTabletop = true,
            topPaneHeightDp = topPaneDp,
            hingeGapDp = gapDp
        )
    }

    if (shortestSide >= 560f) {
        return ChronoWindowLayoutInfo(
            formFactor = ChronoScreenFormFactor.INNER_SQUARE,
            widthDp = safeW,
            heightDp = safeH,
            isCompactHeight = false,
            isCompactWidth = false,
            isFoldableInner = true,
            isTabletop = false
        )
    }

    if (safeW < safeH) {
        return ChronoWindowLayoutInfo(
            formFactor = ChronoScreenFormFactor.OUTER_PORTRAIT,
            widthDp = safeW,
            heightDp = safeH,
            isCompactHeight = false,
            isCompactWidth = safeW < 440f,
            isFoldableInner = false,
            isTabletop = false
        )
    }

    return ChronoWindowLayoutInfo(
        formFactor = ChronoScreenFormFactor.COMPACT_LANDSCAPE,
        widthDp = safeW,
        heightDp = safeH,
        isCompactHeight = safeH < 380f,
        isCompactWidth = safeW < 680f,
        isFoldableInner = false,
        isTabletop = false
    )
}
