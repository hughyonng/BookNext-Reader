# Third-Party Notices

BookNext Reader is licensed under the Apache License 2.0. This file summarizes
the principal third-party software, data, SDKs, and model-distribution terms
used by the project. It does not replace the original license or notice files
distributed by those projects.

## Open-source and open-data components

| Component | Usage in BookNext Reader | License |
|---|---|---|
| Kotlin and kotlinx.coroutines | Application language and concurrency | Apache-2.0 |
| AndroidX, Jetpack Compose, Room, WorkManager, DataStore, Glance, Palette, and Profile Installer | Android UI, persistence, background work, widgets, and startup | Apache-2.0 |
| Hilt / Dagger | Dependency injection | Apache-2.0 |
| OkHttp | HTTP and streaming transport | Apache-2.0 |
| Coil | Image loading | Apache-2.0 |
| Readium Kotlin Toolkit | EPUB parsing, rendering, and navigation | BSD-3-Clause |
| PDFBox-Android / Apache PDFBox | PDF text layers, bookmarks, search, and reflow | Apache-2.0 |
| Apache POI | DOC/DOCX text extraction | Apache-2.0 |
| Markwon | Markdown rendering | Apache-2.0 |
| OpenCC dictionary data | Traditional/Simplified Chinese conversion | Apache-2.0 |
| Google AI Edge LiteRT-LM | On-device model runtime | Apache-2.0 |
| llama.cpp | On-device LLM and offline translation runtime | MIT |
| sqlite-vec | Android local vector index | MIT or Apache-2.0 |

The corresponding source repositories and bundled license files should be
consulted for the authoritative terms of each component.

## SDKs and services with separate terms

### Google ML Kit

The built-in Chinese text-recognition model used for scanned PDFs is provided
through Google ML Kit. Its use is subject to the applicable Google APIs Terms
of Service and ML Kit terms and notices. It is not relicensed by this
repository under Apache-2.0.

### Cloud AI providers

Cloud providers configured by the user, including but not limited to
DeepSeek, Tencent Hunyuan, Zhipu GLM, Alibaba Qwen, Kimi, Doubao, StepFun,
Xiaomi MiMo, SenseNova, and SiliconFlow, are independent third-party services.
Their APIs, pricing, data handling, and model terms are governed by the
respective providers.

## Downloadable models and model weights

The repository does not bundle general-purpose LLM, translation-model, or
embedding-model weights.

The in-app model manager can download models such as Gemma, Qwen, Tencent
Hunyuan Hy-MT3, BGE, and MiniLM variants from their upstream distributors.
Those weights remain subject to their own model licenses and acceptable-use
terms. The Apache-2.0 license for BookNext Reader does not grant rights to
third-party model weights.

## Design references and attribution

The PDF reflow implementation was informed by the public design and layout
rules of the LightRead project (`yzfly/LightRead`, AGPL-3.0). BookNext Reader
states that its PDF reflow implementation was independently written and does
not incorporate LightRead source code. The AGPL-3.0 license therefore applies
to LightRead itself, not to the BookNext Reader implementation.

## Product screenshots

Screenshots in `docs/screenshots/` contain app UI together with book titles,
covers, and short reading excerpts for product demonstration. Copyright in
those books, covers, and excerpts remains with their respective authors,
publishers, translators, or other rights holders. The screenshots do not grant
any license to the underlying book content.
