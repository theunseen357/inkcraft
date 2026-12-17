# InkCraft — Zero-Latency E-Ink Notes for Onyx Boox

Native Android note-taking replacement for **Boox Notes**, engineered specifically for **Onyx Boox Go 10.3** (300 PPI Carta 1200) and **Wacom EMR** styluses such as the **LAMY AL-star EMR**.

## Key Features
- **Zero-Latency Hardware Ink:** Built directly on the official Onyx Pen SDK (`com.onyx.android.sdk:onyxsdk-pen:1.5.4.4`) with pure Android Views + `SurfaceView` (no Compose overhead) and selective partial pen-up E-Ink refreshes (`UpdateMode.HAND_WRITING_REPAINT_MODE`).
- **Paper Editorial Library & Settings:** Portrait live Page-1 cover thumbnails, tabbed folders, filter tabs (`All / Notebooks / PDFs / Folders`), and custom monochrome E-Ink sheets.
- **Floating Islands Editor:** 3 floating monochrome pill islands over an open paper canvas, customizable multi-slot pen dock, hardware-speed dashed Lasso with smooth drag/resize/crop/copy/paste, Hold-to-Snap Auto-Shapes (Line, Square, Rectangle, Circle, Ellipse), 1x–4x pinch zoom & pan, 2-finger double-tap Undo, and Zen Fullscreen.
- **Parallel Open Notebooks Sidebar:** Open multiple notebooks/PDFs in parallel and switch between them in 1 tap while remembering each notebook's page.
- **Full-Screen Page Overview:** Boox-style thumbnail grid with 2/3/4-column density toggles, drag-and-drop reordering, multi-select batch duplicate/delete, and quick page jump.
- **PDF & Boox Notes Support:** Import PDFs to annotate directly, 300 PPI partial Screenshot/Snip from PDFs or notebook pages, import Boox `.note` archives, export multi-page PDFs, and sync to custom storage folders via SAF.
- **In-App GitHub OTA Updates:** Automatically checks GitHub Releases (`0.1`, `0.2`, ..., `0.11`, `0.103`) and downloads/installs signed APKs directly inside the app.

## Building Locally
```bash
./gradlew testDebugUnitTest assembleRelease --console=plain
```
To sign release builds with your permanent keystore, place `keystore.properties` in the project root (excluded from Git via `.gitignore`).
