# BookNext Reader

**Read original-language books without leaving the page.**

BookNext Reader is an actively developed Android e-reader for **frictionless cross-language reading** and **private, evidence-backed book understanding**. It combines a polished Readium-based reading experience with in-page bilingual translation, cloud and on-device AI, spoiler-aware book knowledge, and source citations.

This is not a gamified language-learning app. It is built for readers who want direct access to original books, literature, research, and primary sources while preserving focus, annotations, privacy, and reading flow.

[![Build APK](https://github.com/hughyonng/BookNext-Reader/actions/workflows/build.yml/badge.svg)](https://github.com/hughyonng/BookNext-Reader/actions/workflows/build.yml)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin 2.3](https://img.shields.io/badge/Kotlin-2.3-7F52FF?logo=kotlin&logoColor=white)
![Readium 3.1.2](https://img.shields.io/badge/Readium-3.1.2-2563EB)
![Cloud and On-Device AI](https://img.shields.io/badge/AI-Cloud%20%2B%20On--Device-8B5CF6)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/hughyonng/BookNext-Reader?display_name=tag&sort=semver)](https://github.com/hughyonng/BookNext-Reader/releases/latest)

---

## Why BookNext?

Most e-readers are excellent at rendering books, but translation and AI often live in detached pop-ups or chat windows. That breaks the reading context and makes it difficult to move from an answer back to the evidence in the original text.

| Reader need | Typical workflow | BookNext approach |
|---|---|---|
| Read a foreign-language book | Leave the book, copy text, switch apps, lose position | Bilingual translation is rendered directly inside the book |
| Understand a difficult passage | Ask a generic chatbot with no book context | AI answers use the current book and reading position |
| Avoid spoilers | Manually avoid asking about later chapters | Every retrieval and answer is bounded by the current reading progress |
| Verify an AI answer | Search the book again by hand | Answers can be traced back to source passages and evidence |
| Keep reading private | Send every page to a cloud service | On-device LLMs, embeddings, OCR, and offline translation are available |
| Keep a consistent reading flow | Re-open menus or lose highlights after translation | Text selection, search, annotations, TTS, and progress stay anchored to the original text |

---

## Screenshots

| Library and reading progress | In-page bilingual reading |
| :---: | :---: |
| ![Bookshelf](docs/screenshots/bookshelf.jpg) | ![English and Chinese bilingual reading](docs/screenshots/bilingual-reading.jpg) |

| Spoiler-guarded book Q&A | Knowledge base and reading tools |
| :---: | :---: |
| ![AI Book Q&A](docs/screenshots/ai-book.jpg) | ![Knowledge tools](docs/screenshots/knowledge-tools.jpg) |

| Cloud AI providers with BYOK | On-device model manager |
| :---: | :---: |
| ![Cloud AI providers](docs/screenshots/cloud-ai.jpg) | ![On-device models](docs/screenshots/on-device-models.jpg) |

| Translation modes and prefetch controls | General AI assistant | Knowledge extraction modes |
| :---: | :---: | :---: |
| ![Translation settings](docs/screenshots/translation-settings.jpg) | ![General AI assistant](docs/screenshots/general-ai.jpg) | ![Knowledge extraction modes](docs/screenshots/knowledge-build.jpg) |

---

## Core capabilities

### 1. Bilingual reading inside the page

- Renders translations at **paragraph or sentence level** without replacing the original text.
- Supports **Original**, **Bilingual**, and **Translation-only** display modes.
- Keeps original-text selection, search, highlights, annotations, and TTS behavior stable across display modes.
- Preserves reading position while switching modes or translation granularity.
- Prefetches the next page over Wi-Fi or mobile data to reduce visible translation latency.

### 2. Flexible translation routing

- **Cloud AI:** 10 built-in OpenAI-compatible provider presets, including SiliconFlow, DeepSeek, Zhipu GLM, Alibaba Qwen, Kimi, Doubao, Tencent Hunyuan, StepFun, Xiaomi MiMo, and SenseNova.
- **Custom endpoints:** add any OpenAI-compatible service, with encrypted local API-key storage.
- **On-device LLMs:** select downloaded local models such as Gemma 4 E4B/E2B and Qwen3.5-4B/9B when supported by the device.
- **Offline dedicated translation:** Tencent Hunyuan Hy-MT3 1.8B through `llama.cpp`, with standard and higher-accuracy GGUF options for 102-language translation.
- **Fallback web translators:** optional Microsoft/Bing and Google translation paths for lightweight use.

### 3. Spoiler-safe local book knowledge

- Builds a per-book knowledge base asynchronously with resumable chapter-level tasks.
- Supports an **Efficiency Mode** for high-capability cloud models and a multi-pass **Speed Mode** for smaller or on-device models.
- Extracts chapters, characters, aliases, locations, factions, items, events, and source evidence.
- Uses SQLite **FTS5 + BM25** for offline passage retrieval and clickable source citations.
- Includes local embedding models (`BGE Small ZH`, `all-MiniLM-L6-v2`, and experimental `BGE-M3`) with a `sqlite-vec` foundation for hybrid retrieval experiments.
- Applies a strict reading-position boundary to AI Q&A, character relationships, timelines, recaps, and evidence retrieval: unread chapters are excluded before results are assembled.

### 4. Reading-first document pipeline

- Core formats: **EPUB, PDF, TXT, MOBI/AZW3**, with additional text and document paths for DOC/DOCX, Markdown, and HTML.
- Text-based PDFs can be reflowed into EPUB-like layouts.
- Scanned or garbled PDFs can be recognized on-device with ML Kit, then searched, selected, translated, and read aloud.
- Traditional/Simplified Chinese conversion uses OpenCC dictionary data.
- Includes system TTS, sentence highlighting, auto page turn, bookmarks, annotations, quote cards, reading statistics, and local ZIP backup/restore.

---

## Architecture

BookNext keeps the reading experience as the source of truth. AI layers attach to stable text locations rather than creating a second, disconnected document.

```text
EPUB / PDF / TXT
       |
       v
Stable chapter, paragraph, and sentence anchors
       |
       +------------------------+
       |                        |
       v                        v
Bilingual translation      Book extraction
overlay in the reader      (chapters, entities,
       |                    aliases, events,
       |                    items, evidence)
       |                        |
       v                        v
Selection / search /        Room + SQLite FTS5
annotations / TTS           + optional sqlite-vec
       |                        |
       +------------+-----------+
                    |
                    v
       Reading-position-aware retrieval
                    |
                    v
        Cited AI answer inside the book
```

### Reliability choices

- Original text nodes remain intact; translations are layered over stable anchors.
- Network and local AI providers share the same generation interface and streaming/cancellation behavior.
- Knowledge extraction and vector indexing are isolated from the reading database.
- Incremental indexing compares stable chapter IDs and content hashes, so unchanged chapters do not need to be re-embedded.
- AI features degrade gracefully: cloud failures do not disable the reader, and vector-index failures do not disable FTS.

---

## Supported AI runtimes

| Runtime | Examples | Network |
|---|---|---|
| Cloud OpenAI-compatible APIs | DeepSeek, Tencent Hunyuan, Zhipu GLM, Qwen, Kimi, Doubao, StepFun, MiMo, SenseNova, SiliconFlow | Required |
| Local/LAN model server | Ollama and custom OpenAI-compatible endpoints | Optional |
| On-device general LLM | Gemma 4 E4B/E2B, Qwen3.5-4B/9B | Offline |
| On-device translation model | Tencent Hunyuan Hy-MT3 1.8B | Offline |
| On-device embeddings | BGE Small ZH, MiniLM, experimental BGE-M3 | Offline |

Provider availability and model names can change upstream. The app allows manual model IDs when discovery is unavailable.

---

## Tech stack

- **Language and UI:** Kotlin 2.3, Jetpack Compose, Material 3, Coroutines/Flow, Hilt
- **Reading engine:** Readium Kotlin Toolkit 3.1.2, Navigation, ViewModel
- **Storage and search:** Room 2.7.2, bundled SQLite, FTS5, `sqlite-vec`
- **Networking:** OkHttp with SSE streaming, OpenAI-compatible APIs
- **On-device AI:** Google AI Edge LiteRT-LM, `llama.cpp` through JNI/NDK/CMake
- **Document processing:** PDFium, Android PDF rendering, ML Kit text recognition
- **Language utilities:** OpenCC dictionary data
- **Platform:** Android API 26+, target API 35

---

## Build locally

### Requirements

- JDK 21
- Android SDK 35
- Gradle 8.7
- Android NDK/CMake for the offline `llama.cpp` translation runtime

### Standard build

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

On Windows:

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
```

### Build with offline translation support

Point Gradle to a local `llama.cpp` checkout:

```bash
gradle assembleDebug -PllamaDir=/absolute/path/to/llama.cpp
```

The app still builds without the native runtime; offline translation will report that the installed build does not include the engine.

---

## Project layout

```text
app/src/main/java/com/booknext/app/
├── ai/          AI providers, generation, extraction, embeddings, evaluation
├── data/        Room, repositories, backups, search stores, synchronization
├── offline/     Offline translation routing and GGUF models
├── pdf/         PDF classification, text extraction, OCR, and reflow
├── ui/          Reader, library, AI assistant, knowledge center, settings
└── util/        Text processing, OpenCC conversion, shared utilities
```

Build automation lives in [`.github/workflows/build.yml`](.github/workflows/build.yml). Native AI dependencies are pinned in [`.github/llama-cpp.ref`](.github/llama-cpp.ref).

---

## Project status and roadmap

BookNext is under active development in the `v3.0` series. The current focus is not feature count, but **measurable reading and knowledge quality**: retrieval ranking, evidence precision, event salience, item promotion, and spoiler safety.

Planned work:

- Native xAI Grok provider preset, streaming behavior, and structured-output benchmarking.
- Passage-level and evidence-level retrieval evaluation across short, medium, and long books.
- More reliable query rewriting and multi-evidence retrieval for whole-book questions.
- Larger, manually reviewed golden sets for event extraction and key-item promotion.
- Production-quality incremental hybrid retrieval once local embedding benchmarks justify enabling it by default.
- Expanded high-quality local/cloud voice synthesis options.

---

## Privacy model

- Books, annotations, reading progress, and local knowledge indexes are stored on the device.
- When an on-device model is selected, inference does not require a network connection.
- Cloud AI is opt-in and uses the API key and endpoint configured by the user.
- API keys are encrypted before local persistence.
- The spoiler guard filters unread chapters before retrieval rather than hiding them after generation.

---

## License

Copyright 2026 BookNext Reader contributors.

BookNext Reader is licensed under the [Apache License, Version 2.0](LICENSE).

Third-party components and model-distribution terms are summarized in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The summary does not replace
the original license texts shipped with those projects.
