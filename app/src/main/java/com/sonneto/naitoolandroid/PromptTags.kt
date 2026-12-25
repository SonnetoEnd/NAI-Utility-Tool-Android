package com.sonneto.naitoolandroid

// Positive quality, full negative and light negative presets, in that order.
internal val promptTags = mapOf(
    "nai-diffusion-4-5-full" to listOf(
        "very aesthetic, masterpiece, no text",
        "lowres, artistic error, film grain, scan artifacts, worst quality, bad quality, jpeg artifacts, very displeasing, chromatic aberration, dithering, halftone, screentone, multiple views, logo, too many watermarks, negative space, blank page",
        "lowres, artistic error, scan artifacts, worst quality, bad quality, jpeg artifacts, multiple views, very displeasing, too many watermarks, negative space, blank page"
    ),
    "nai-diffusion-4-5-curated" to listOf(
        "masterpiece, no text, -0.8::feet::, rating:general",
        "blurry, lowres, upscaled, artistic error, film grain, scan artifacts, worst quality, bad quality, jpeg artifacts, very displeasing, chromatic aberration, halftone, multiple views, logo, too many watermarks, negative space, blank page",
        "blurry, lowres, upscaled, artistic error, scan artifacts, jpeg artifacts, logo, too many watermarks, negative space, blank page"
    ),
    "nai-diffusion-4-full" to listOf(
        "no text, best quality, very aesthetic, absurdres",
        "blurry, lowres, error, film grain, scan artifacts, worst quality, bad quality, jpeg artifacts, very displeasing, chromatic aberration, multiple views, logo, too many watermarks",
        "blurry, lowres, error, worst quality, bad quality, jpeg artifacts, very displeasing"
    ),
    "nai-diffusion-4-curated-preview" to listOf(
        "rating:general, amazing quality, very aesthetic, absurdres",
        "blurry, lowres, error, film grain, scan artifacts, worst quality, bad quality, jpeg artifacts, very displeasing, chromatic aberration, logo, dated, signature, multiple views, gigantic breasts",
        "blurry, lowres, error, worst quality, bad quality, jpeg artifacts, very displeasing, logo, dated, signature"
    ),
    "nai-diffusion-3" to listOf(
        "best quality, amazing quality, very aesthetic, absurdres",
        "lowres, {bad}, error, fewer, extra, missing, worst quality, jpeg artifacts, bad quality, watermark, unfinished, displeasing, chromatic aberration, signature, extra digits, artistic error, username, scan, [abstract]",
        "lowres, jpeg artifacts, worst quality, watermark, blurry, very displeasing"
    ),
    "nai-diffusion-furry-3" to listOf(
        "{best quality}, {amazing quality}",
        "{{worst quality}}, [displeasing], {unusual pupils}, guide lines, {{unfinished}}, {bad}, url, artist name, {{tall image}}, mosaic, {sketch page}, comic panel, impact (font), [dated], {logo}, ych, {what}, {where is your god now}, {distorted text}, repeated text, {floating head}, {1994}, {widescreen}, absolutely everyone, sequence, {compression artifacts}, hard translated, {cropped}, {commissioner name}, unknown text, high contrast",
        "{worst quality}, guide lines, unfinished, bad, url, tall image, widescreen, compression artifacts, unknown text"
    ),
)
