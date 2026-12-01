package com.hyperboom.ui.overlay

/**
 * 液态玻璃 + 水波纹的 AGSL 着色器。
 *
 * ## 坐标系（这里是唯一容易搞错的地方）
 *
 * 着色器内部**全部用屏幕坐标**算，不做半屏半图的混算。
 *
 * - `fragCoord` 是画布坐标（窗口左上为 0）；
 * - `uShift` 是窗口原点在屏幕上的位置；
 * - 所以 `p = fragCoord + uShift` 就是**屏幕坐标**；
 * - `uBall` 也传屏幕坐标；
 * - 位图是整屏截图，它的坐标原点也是屏幕原点 → `uTex.eval(p)` 直接用。
 *
 * 预览页里画布和位图同源，`uShift` 传 0，同一套公式照样成立。
 *
 * 为什么强调这点：之前写成 `eval(p - uShift)`，符号反了，
 * 球里的内容会整体偏一个"两倍窗口原点"的距离 —— 越靠下偏得越多，
 * 而且预览页（uShift=0）完全看不出问题，只有真机才炸。
 *
 * ## 为什么球内不做分支
 *
 * SkSL 允许在条件里调 `eval`，但把 4 次采样放在 if 里没有任何性能收益
 * （条件只在出场/退场那几帧为假），却多一个驱动兼容性风险。
 * 所以整段算完、再按遮罩 mix —— 球外 glassMask=0，结果不受影响。
 */
internal object GlassShader {

    val FRAGMENT = """
        uniform shader uTex;
        uniform float uHasBackdrop; // 1 only for a usable capture; 0 still draws the SAME shell

        uniform float2 uTexSize;   // 位图尺寸，采样钳制用
        uniform float2 uShift;     // 窗口原点在屏幕上的位置
        uniform float2 uBall;      // 球心（屏幕坐标）
        uniform float uBallR;      // 球本体半径（入场/退场 × 呼吸）
        uniform float uOutlineWave; // 外轮廓波浪幅度（0 = 正圆）
        uniform float uOutlineWaveShape; // 0 = 有机，1 = 三角，2 = 波浪
        uniform float2 uBallAxes;  // 整颗球的弹性长/短轴
        uniform float2 uBallRotation; // cos(theta), sin(theta)
        uniform float uRippleR;    // 水波半径不参与呼吸形变
        uniform float uBallA;      // 整体不透明度
        uniform float uReleaseProgress; // 仅在回圆完成后的放大退场阶段为正
        uniform float uDim;        // 球外压暗
        uniform float uZoom;       // 球内放大
        uniform float uRefract;    // 折射强度
        uniform float uChroma;     // 边缘色散
        uniform float uFlow;       // 液态流动
        uniform float uFront;      // 波纹波前（× 球半径）
        uniform float uRAmp;       // 波纹位移强度（px）
        uniform float uRFade;      // 长按波纹包络 0..1
        uniform float uReleaseFront; // 松手波前的屏幕像素半径
        uniform float uReleaseReach; // 长按范围 + 0.75 倍球半径
        uniform float uReleaseAmp;
        uniform float uReleaseFade;
        uniform float uRRange;     // 波纹最远范围（× 球半径）
        uniform float uReleaseSpeed; // 松手行波速度倍率 0.3..2.5
        uniform float uReleaseWave;  // 松手行波波长倍率 0.5..2.0
        uniform float uTime;       // 秒
        uniform float3 uDimColor;  // 压暗纯色

        float releaseSoftening() {
            return smoothstep(0.0, 0.50, clamp(uReleaseProgress, 0.0, 1.0));
        }
        float sphereShape(float radiusRatio) {
            float soften = releaseSoftening();
            // Held sphere stays sharp. Release spreads its alpha edge into a wide soft transition.
            return 1.0 - smoothstep(mix(0.985, 0.87, soften), mix(1.02, 1.20, soften), radiusRatio);
        }

        /*
         * ==================== 外轮廓：正圆 → 被轻压过的有机球 ====================
         *
         * ## 参考形态
         *
         * 取自液态 blob 类的有机形状参考：**整体接近圆**，只有 2~3 个低频起伏，
         * 幅度中等（±5% 左右），没有任何尖角、没有内凹。
         * 它看起来像"被轻轻捏了一下的球"，而不是齿轮、花瓣或三角形。
         *
         * ## 之前两版为什么不像
         *
         * - 第一版 `r * (1 + amp*w)`，只有 3+2 个低频波峰乘在半径上 → 圆角三角形；
         * - 第二版用了 9/13/21 三个高频叠加 → 40dp 下细节糊成锯齿，读不出"波浪"。
         *
         * 问题出在**频率太高**：球在手机上只有 40dp 左右，一个波长不到 2dp 的
         * 起伏根本没法被眼睛解析成一个形状，只会变成毛边。
         * 有机感来自"少而大"的起伏，不是"多而小"。
         *
         * ## 现在
         *
         *     r' = 1 - amp * (0.55*sin(3θ + t) + 0.30*sin(4θ - 1.3t + 1.9))
         *
         * - 主频 3 波，叠 4 波：两个频率互质，波峰不会等距，破掉机械感；
         * - 两条相位反向推进，起伏沿圆周缓慢游走，看起来是液态在动；
         * - 位移取**内收**（`1 - amp*w`），球永远不涨出原外径，不与阴影/辉光错位；
         * - amp 默认 0.05：半径的 5%。40dp 球上是 ±1dp，肉眼明确可辨，
         *   但又不会让球看起来被压扁。
         *
         * ## 只改半径
         *
         * 折射、色散、高光、边缘增亮、水波纹、压暗层读到的 r / q 与旧代码
         * 完全同量纲（r=1 仍是球缘），球内的成像一个像素都没动。
         * 变的只有外轮廓画成什么样。
         */
        float outlineRadius(float2 q) {
            float amp = uOutlineWave;
            if (amp <= 0.0001) { return 1.0; }
            float theta = atan(q.y, q.x);
            /*
             * 两套波形，由 uOutlineWaveShape 选择：
             *
             * 0 = 有机（默认）：3+4 低频，参考液态 blob，整体偏圆、像被轻压了一下；
             * 1 = 波浪：3+2 低频，起伏更鼓更明显，是最早那一版。
             *
             * 两套都是低频。球只有 40dp 左右，波长小于 2dp 的起伏眼睛
             * 解析不出来，只会糊成毛边 —— 高频那版已经被否掉过一次。
             */
            float wave;
            if (uOutlineWaveShape < 0.5) {
                /* 0 = 有机：3+4 低频，整体偏圆、像被轻压了一下。 */
                wave = 0.55 * sin(3.0 * theta + uTime * 0.85)
                     + 0.30 * sin(4.0 * theta - uTime * 1.10 + 1.9);
            } else if (uOutlineWaveShape < 1.5) {
                /*
                 * 1 = 三角：单频 3 波。
                 *
                 * 三个鼓包正好对应三角形的三个顶点；配合 12% 的大幅度，
                 * 球会被顶成带棱的三角轮廓。叠的 0.12 高次项是为了让
                 * 鼓包顶部略微收尖，否则看起来只会是"三个圆泡"。
                 */
                wave = sin(3.0 * theta - uTime * 0.55)
                     + 0.12 * sin(6.0 * theta + 1.3);
            } else {
                /*
                 * 2 = 波浪：9/13/21 三个互质高频，起伏浅而密。
                 * 就是原先备份的那一版"很多波浪"的形态。
                 */
                wave = 0.62 * sin(9.0 * theta + uTime * 1.15)
                     + 0.26 * sin(13.0 * theta - uTime * 0.83 + 1.1)
                     + 0.12 * sin(21.0 * theta + uTime * 1.47 + 2.3);
            }
            /* 球心附近的位移必须连续收敛到 0，否则中心会出现一个洞。 */
            float m = max(length(q), 1e-4);
            return 1.0 - amp * wave * smoothstep(0.0, 0.55, m);
        }

        // Every part of the sphere (body, rim, highlight and lens) uses ONE local geometry.
        float2 ballLocal(float2 v) {
            float c = uBallRotation.x;
            float s = uBallRotation.y;
            float2 local = float2(c * v.x + s * v.y, -s * v.x + c * v.y);
            return local / max(uBallAxes, float2(0.05));
        }
        float2 ballScreen(float2 v) {
            float2 local = v * uBallAxes;
            float c = uBallRotation.x;
            float s = uBallRotation.y;
            return float2(c * local.x - s * local.y, s * local.x + c * local.y);
        }

        // xy = real sampling displacement; z = feathered coverage of one ripple.
        float3 waterRipple(float2 p, float frontPx, float amplitude, float fade,
                           float fadeStartPx, float fadeEndPx) {
            if (fade <= 0.002 || amplitude <= 0.004) { return float3(0.0); }
            /*
             * Gate radially only.
             *
             * There used to be an axis-aligned `uBandRect` early-out here. Where that
             * rectangle crossed the visible band it produced a hard straight edge, which
             * is the "dark grey box" seen while dragging the sphere to the screen sides.
             * The distance check below is already the cheap early-out, so the rectangle
             * adds cost-free-but-visible artefacts for no benefit.
             */
            float2 d = p - uBall;
            float dist = max(length(d), 0.001);
            float R = max(uRippleR, 1.0);
            float delta = dist - frontPx;
            // A travelling annulus, not an opaque fullscreen snapshot.
            // Skip expensive sine/texture work for all pixels far from this frame's wave band.
            if (abs(delta) > R * 2.16 || dist > fadeEndPx) { return float3(0.0); }
            float x = delta / (R * 0.72);
            float band = exp(-x * x);
            float wave = sin((dist - frontPx) / (R * 0.16))
                       + 0.45 * sin((dist - frontPx) / (R * 0.31) + 1.2);
            float outside = smoothstep(1.0, 1.10, dist / R);
            float far = 1.0 - smoothstep(fadeStartPx, fadeEndPx, dist);
            float env = band * fade * outside * far;
            float coverage = clamp(smoothstep(0.06, 0.55, abs(wave) * env), 0.0, 0.92);
            return float3((d / dist) * wave * env * amplitude, coverage);
        }

        /*
         * ==================== 松手行波场 ====================
         *
         * 旧实现只有一个高斯环带 + 一条正弦，波前整体外推，
         * 看上去就是"几个规矩的圆圈往外散"，不像水。
         *
         * 真正扩散的水波有三个特征，逐个补上：
         * 1. 波列而不是单环：球缘起振后持续跟出多个波峰，同时能看到
         *    2~3 圈波峰交替推进，峰间距由波长决定。
         * 2. 随距离衰减：能量按 1/(1+k r^2) 掉，远处自然变平，
         *    不会一路同样强度直到边界突然消失。
         * 3. 相位错落：与角度相关的轻微相位偏移，破掉同心圆的整齐感。
         *
         * 速度由 uReleaseSpeed 控制（波前与相位推进同时缩放），
         * 波长由 uReleaseWave 控制（峰间距）。
         */
        float3 releaseWaveField(float2 p, float frontPx, float amplitude, float fade,
                                float fadeStartPx, float fadeEndPx) {
            if (fade <= 0.002 || amplitude <= 0.004) { return float3(0.0); }
            float2 d = p - uBall;
            float dist = max(length(d), 0.001);
            float R = max(uRippleR, 1.0);

            float outside = smoothstep(0.92, 1.06, dist / R);
            float far = 1.0 - smoothstep(fadeStartPx, fadeEndPx, dist);
            if (far <= 0.002 || outside <= 0.002) { return float3(0.0); }

            float speed = clamp(uReleaseSpeed, 0.2, 3.0);
            float waveScale = clamp(uReleaseWave, 0.4, 2.5);

            float travel = dist / R;
            float head = frontPx / R;
            float behind = head - travel;
            if (behind < -0.30) { return float3(0.0); }

            /*
             * 相位推进必须绑定在"这次松手的进展"上，不能直接用 uTime。
             * uTime 是全局秒数一直涨，直接加进去会让水波变成常驻抖动，
             * 而不是松手后扩散一圈就散掉。
             */
            float prog = clamp(uReleaseProgress, 0.0, 1.0);
            float ang = atan(d.y, d.x);
            float jitter = 0.22 * sin(ang * 3.0 + prog * 5.5 * speed)
                         + 0.11 * sin(ang * 5.0 - prog * 8.0 * speed + 1.7);

            float waveLen = max(0.16, R * 0.19 * waveScale);
            float phase = (dist - frontPx) / waveLen + jitter + prog * 7.0 * speed;

            float main = sin(phase);
            float secondary = 0.42 * sin(phase * 2.07 + 0.9) + 0.18 * sin(phase * 3.61 - 1.4);

            float headEdge = smoothstep(-0.30, 0.12, behind);
            float decay = 1.0 / (1.0 + 0.55 * travel * travel);
            float envelope = exp(-max(0.0, behind) * 0.22);

            float wave = (main + secondary) * headEdge * decay * envelope;
            float env = fade * outside * far;
            float coverage = clamp(smoothstep(0.05, 0.42, abs(wave) * env), 0.0, 0.86);
            return float3((d / dist) * wave * env * amplitude, coverage);
        }

        /* 长按/拖动时球外那圈折射已按用户要求移除，这里不再有环状位移。 */

        /* 球面白边 + 左上镜面高光。和 Canvas 版 GlassOrb 同一套观感。 */
        float3 drawShell(float3 col, float2 q, float r, float a) {
            float glass = 0.014 + 0.15 * pow(clamp(r, 0.0, 1.0), 3.0);
            col = mix(col, float3(1.0, 1.0, 1.0), glass * a);

            float soften = releaseSoftening();
            float rim = smoothstep(mix(0.735, 0.69, soften), mix(0.995, 0.93, soften), r)
                      * (1.0 - smoothstep(mix(0.995, 0.94, soften), mix(1.05, 1.19, soften), r));
            // Suppress the harsh white outline instead of merely fading a sharp line.
            col = mix(col, float3(1.0, 1.0, 1.0), rim * mix(0.92, 0.55, soften) * a);

            float2 hl = q - float2(-0.42, -0.52);
            float spec = exp(-dot(hl, hl) / 0.15) * 0.52;
            return col + float3(spec * a, spec * a, spec * a);
        }

        // Outside all ripple bands: translucent dim only, so the underlying app remains live.
        // Timed press/release waves and the attached ring share a single displaced sample.
        half4 dimLayer(float2 p) {
            float a = clamp(uDim, 0.0, 0.85);
            float3 base = uDimColor * a;
            float aOut = a;
            // No capture means no displaced text. Do not sample a black/placeholder bitmap.
            if (uHasBackdrop < 0.5) { return half4(half3(base), half(a)); }
            float R = max(uRippleR, 1.0);
            float pressRange = uRRange * R;
            float3 press = waterRipple(p, uFront * R, uRAmp, uRFade,
                                       pressRange * 0.55, pressRange);
            // Release stays local, ending 0.75 sphere radii farther than the press range.
            float3 release = releaseWaveField(p, uReleaseFront, uReleaseAmp, uReleaseFade,
                                              max(R, uReleaseReach - R * 0.72), uReleaseReach);
            float ringA = clamp(1.0 - (1.0 - press.z) * (1.0 - release.z), 0.0, 0.92);
            if (ringA > 0.002) {
                // Sample once for all local water effects; pixels outside their bands stay live.
                // clamp keeps the fetch inside the bitmap so a sphere near a screen edge cannot
                // pull undefined texels in.
                float2 pD = p + press.xy + release.xy;
                float3 ringTex = uTex.eval(clamp(pD, float2(0.0), uTexSize)).rgb;
                float3 ringCol = mix(ringTex, uDimColor, clamp(uDim, 0.0, 1.0));
                aOut = clamp(a + (1.0 - a) * ringA, 0.0, 1.0);
                /*
                 * Premultiplied "ring over dim" composite:
                 *   rgb = ringCol * ringA + (uDimColor * a) * (1 - ringA)
                 * which is exactly mix(uDimColor * a, ringCol, ringA) — already premultiplied,
                 * so it must NOT be multiplied by aOut again. An extra multiply darkened the
                 * band toward the dim colour, which is why every wave looked black.
                 */
                base = mix(uDimColor * a, ringCol, ringA);
            }
            return half4(half3(base), half(aOut));
        }

        // Broader/lighter hollow ring underneath, occluded by the actual (feathered) sphere.
        half4 underSphere(float2 p) {
            half4 layer = dimLayer(p);
            if (uBallA <= 0.003) { return layer; }
            float R = max(uBallR, 1.0);
            float ballDistance = length(ballLocal(p - uBall)) / R;
            float2 v = p - uBall - float2(0.0, R * 1.10);
            float extent = R * 1.66;
            if (abs(v.x) <= extent && abs(v.y) <= extent) {
                float d = length(v) / R; // Shadow circle itself never becomes an ellipse.
                float inner = smoothstep(0.58, 1.10, d);
                float outer = 1.0 - smoothstep(1.10, 1.66, d);
                float ballShape = sphereShape(ballDistance);
                float shadowA = 0.070 * inner * outer * uBallA * (1.0 - ballShape);
                float3 rgb = layer.rgb * (1.0 - shadowA) + float3(65.0, 68.0, 78.0) / 255.0 * shadowA;
                float a = layer.a + (1.0 - layer.a) * shadowA;
                layer = half4(half3(rgb), half(a));
            }
            // A small local light pool, not a fullscreen brightness change or sampled backdrop.
            float glowA = 0.12 * releaseSoftening() * uBallA
                        * (1.0 - smoothstep(0.45, 1.65, ballDistance));
            if (glowA > 0.001) {
                float3 rgb = layer.rgb * (1.0 - glowA) + float3(247.0, 250.0, 255.0) / 255.0 * glowA;
                float a = layer.a + (1.0 - layer.a) * glowA;
                layer = half4(half3(rgb), half(a));
            }
            return layer;
        }

        half4 main(float2 fragCoord) {
            float2 p = fragCoord + uShift;
            float R = max(uBallR, 1.0);

            float2 q = ballLocal(p - uBall) / R;
            /*
             * 外轮廓用波浪半径，球内的 q 系数保持不变。
             *
             * r 仍然是"到球心的距离 / 球半径"，取值 1.0 就是球缘 ——
             * 与旧实现同量纲，所以折射（用 r、r2）、高光、边缘模糊、
             * 内阴影全都按原样工作，只有 sphereShape 收到的比值换成了
             * 相对波浪轮廓的比值，于是画出来的边界变成水球。
             */
            /*
             * 波浪半径：把"到球心的距离"折成"相对波浪轮廓的比值"。
             *
             * outlineRadius 返回的是轮廓在 theta 方向上的半径（以球半径为 1），
             * 除以它之后，球缘仍然落在 r=1，折射/高光读到的 r 与旧实现同量纲。
             */
            float rho = max(length(q), 1e-4);
            float r = rho / max(outlineRadius(q), 1e-3);
            float r2 = r * r;
            float ballMask = sphereShape(r) * uBallA;
            /*
             * 球不可见：整屏只画压暗层（波纹已经在 dimLayer 里做掉了）。
             * 一个像素都不采样背景，所以下面是实时的。
             */
            if (ballMask <= 0.002) {
                return underSphere(p);
            }

            if (uHasBackdrop < 0.5) {
                // Same material profile as the textured sphere: shell, highlight, geometry,
                // shadow and softened release. Only the unavailable photo refraction is omitted.
                float shellInk = drawShell(float3(0.0), q, r, 1.0).r;
                float light = 0.10 * releaseSoftening() * (1.0 - smoothstep(0.35, 1.35, r));
                float cover = clamp(mix(shellInk, 1.0, light), 0.0, 1.0) * ballMask;
                half4 under = underSphere(p);
                float aOut = under.a + (1.0 - under.a) * cover;
                float3 pre = under.rgb * (1.0 - cover) + float3(1.0) * cover;
                return half4(half3(pre), half(aOut));
            }

            /* 球内：液态玻璃，采样按下瞬间那张图（这部分只能是冻图） */
            float3 col = uTex.eval(clamp(p, float2(0.0, 0.0), uTexSize)).rgb;
            float z = sqrt(max(0.0, 1.0 - min(r2, 1.0)));
            float edge = 1.0 - z;
            float2 lp = (p - uBall) / max(uZoom, 0.01) + uBall;
            float2 localNormal = q / max(r, 1e-4);
            float2 stretchedNormal = ballScreen(localNormal);
            float2 n = stretchedNormal / max(length(stretchedNormal), 1e-4);
            float2 refr = stretchedNormal * pow(edge, 1.7) * uRefract * R;
            float wob = sin(uTime * 1.55 + r * 6.2) * 0.5 + 0.5;
            float wob2 = sin(uTime * 0.90 - r * 3.4 + q.x * 2.1) * 0.5 + 0.5;
            refr *= 1.0 + uFlow * (wob - 0.5) * 0.9 + uFlow * (wob2 - 0.5) * 0.45;
            float2 gp = lp + refr;
            float ca = uChroma * (0.22 + edge * 1.15);
            float cr = uTex.eval(clamp(gp + n * ca, float2(0.0, 0.0), uTexSize)).r;
            float3 centerTex = uTex.eval(clamp(gp, float2(0.0, 0.0), uTexSize)).rgb;
            float cg = centerTex.g;
            float cb = uTex.eval(clamp(gp - n * ca, float2(0.0, 0.0), uTexSize)).b;
            float3 glassCol = float3(cr, cg, cb);
            float soften = releaseSoftening();
            float edgeBlur = smoothstep(0.60, 0.98, r) * soften;
            if (edgeBlur > 0.002) {
                // Five-tap texture blur only near the releasing sphere edge. Center text stays clear.
                float blurPx = min(12.0, R * 0.055) * edgeBlur;
                float3 blurred = centerTex * 0.40;
                blurred += uTex.eval(clamp(gp + float2(blurPx, 0.0), float2(0.0), uTexSize)).rgb * 0.15;
                blurred += uTex.eval(clamp(gp - float2(blurPx, 0.0), float2(0.0), uTexSize)).rgb * 0.15;
                blurred += uTex.eval(clamp(gp + float2(0.0, blurPx), float2(0.0), uTexSize)).rgb * 0.15;
                blurred += uTex.eval(clamp(gp - float2(0.0, blurPx), float2(0.0), uTexSize)).rgb * 0.15;
                glassCol = mix(glassCol, blurred, edgeBlur);
            }
            glassCol = mix(glassCol, float3(1.0, 1.0, 1.0),
                           smoothstep(0.82, 1.0, min(r, 1.0)) * 0.45);
            glassCol = drawShell(glassCol, q, r, 1.0);
            glassCol = mix(glassCol, float3(247.0, 250.0, 255.0) / 255.0,
                           0.10 * soften * (1.0 - smoothstep(0.35, 1.35, r)));
            /*
             * ==================== 球缘过渡：不能混暗色 ====================
             *
             * 之前这里写的是 mix(rim.rgb, glassCol * ballMask, ballMask)，
             * 而 rim.rgb 是压暗纯色（#11141B）—— 松手放大时 ballMask 从 1 往下掉，
             * 暗色就被渐渐混进球里，观感就是"球放大过程中变成灰球"。
             *
             * 现在：球体颜色**只由图片决定**，绝不掺压暗色；
             * 淡出靠 alpha 单独控制，颜色全程不变灰。
             *
             * 预乘输出：rgb 已经乘过 aOut，系统合成就对了。
             */
            /*
             * 球缘形状遮罩（不含 uBallA）与整体不透明度分开：
             *
             *   shape  —— 只管"哪里是球"，用来做边缘过渡；
             *   uBallA —— 只管"球有多实"，松手放大时从 1 平滑降到 0。
             *
             * 这样放大过程中球颜色恒定不变灰，只是逐渐变淡直到消失。
             */
            float shape = sphereShape(r);

            half4 rim = underSphere(p);
            /*
             * 球体按 shape 覆盖，alpha 用 uBallA 淡出：
             *   aOut  = rim.a + (1 - rim.a) * shape * uBallA
             *   rgb   = rim.rgb*(1-覆盖量) + glassCol*覆盖量   （预乘）
             */
            float cover = shape * uBallA;
            float aOut = clamp(rim.a + (1.0 - rim.a) * cover, 0.0, 1.0);
            float3 pre = rim.rgb * (1.0 - cover) + glassCol * cover;
            return half4(half3(pre.r, pre.g, pre.b), half(aOut));
        }
    """
}
