# ytm-cmd-widget

Widget Android pour YouTube Music inspiré de Nothing OS / CMD (Jetpack Glance).

## Formats supportés (`SizeMode.Responsive`)
- **4×2 (compact)** : lecteur mini + contrôles + onglets de styles.
- **4×3 (complet)** : lecteur double-bloc + titre matriciel + 4 pochettes de suggestions.

## Architecture
- `TrackModels.kt` : modèles, constantes et normalisation pure JVM (testée dans `TrackUtilsTest.kt`).
- `MusicRepository.kt` : source de vérité unique DataStore, cache mémoire LRU + disque (100 pochettes `160×160`), flux réactif `Flow<WidgetUiState>`.
- `MusicListenerService.kt` : écoute temps réel via `OnActiveSessionsChangedListener` et `MediaController.Callback`.
- `SuggestionsWorker.kt` : rafraîchissement RSS et pochettes en arrière-plan via `WorkManager`.
- `NothingDotRenderer.kt` : rendu matriciel thread-safe respectant les accents français.
- `YtmGlanceWidget.kt` : interface Jetpack Glance responsive et actions paramétrées.
