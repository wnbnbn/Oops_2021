#!/usr/bin/env bash
set -euo pipefail
KOTLIN_DIR=$(mktemp -d)
trap 'rm -rf "$KOTLIN_DIR"' EXIT
CORE=app/src/main/java/com/localfeed/app/core
kotlinc "$CORE/HoloMotion.kt" tools/HoloMotionTest.kt -include-runtime -d "$KOTLIN_DIR/holo-motion.jar"
java -jar "$KOTLIN_DIR/holo-motion.jar"
kotlinc "$CORE/HoloMaterial.kt" tools/HoloMaterialTest.kt -include-runtime -d "$KOTLIN_DIR/holo-material.jar"
java -jar "$KOTLIN_DIR/holo-material.jar"
kotlinc "$CORE/InboxWork.kt" tools/InboxWorkTest.kt -include-runtime -d "$KOTLIN_DIR/inbox-work.jar"
java -jar "$KOTLIN_DIR/inbox-work.jar"
kotlinc "$CORE/MediaRecord.kt" app/src/main/java/com/localfeed/app/data/TreeScanner.kt tools/inbox-stubs/*.kt tools/inbox-index-stubs/*.kt tools/TreeScannerInboxTest.kt -include-runtime -d "$KOTLIN_DIR/inbox-index.jar"
java -jar "$KOTLIN_DIR/inbox-index.jar"
kotlinc app/src/main/java/com/localfeed/app/data/DownloadInbox.kt tools/inbox-stubs/*.kt tools/DownloadInboxTest.kt -include-runtime -d "$KOTLIN_DIR/inbox.jar"
java -jar "$KOTLIN_DIR/inbox.jar"
kotlinc "$CORE/InboxWork.kt" app/src/main/java/com/localfeed/app/data/DownloadInbox.kt app/src/main/java/com/localfeed/app/ui/TaskCenter.kt tools/inbox-stubs/*.kt tools/TaskCenterInboxHistoryTest.kt -include-runtime -d "$KOTLIN_DIR/inbox-history.jar"
java -jar "$KOTLIN_DIR/inbox-history.jar"
kotlinc "$CORE/CardGeometry.kt" tools/CardGeometryTest.kt -include-runtime -d "$KOTLIN_DIR/geometry.jar"
java -jar "$KOTLIN_DIR/geometry.jar"
kotlinc "$CORE/CardGames.kt" tools/CardGamesTest.kt -include-runtime -d "$KOTLIN_DIR/cards.jar"
java -jar "$KOTLIN_DIR/cards.jar"
kotlinc "$CORE/MediaRecord.kt" "$CORE/WeightedFeedEngine.kt" tools/FeedEngineSmokeTest.kt -include-runtime -d "$KOTLIN_DIR/feed.jar"
java -jar "$KOTLIN_DIR/feed.jar"
kotlinc "$CORE/MediaRecord.kt" "$CORE/WeightedFeedEngine.kt" app/src/main/java/com/localfeed/app/feed/FeedSession.kt tools/FeedSessionStateTest.kt -include-runtime -d "$KOTLIN_DIR/session.jar"
java -jar "$KOTLIN_DIR/session.jar"
kotlinc "$CORE/MediaRecord.kt" app/src/main/java/com/localfeed/app/ui/AlbumQuery.kt tools/AlbumQueryTest.kt -include-runtime -d "$KOTLIN_DIR/album.jar"
java -jar "$KOTLIN_DIR/album.jar"
# These stubs exercise cached signatures/algorithm only; Android decoder is compiled by assembleDebug.
kotlinc -nowarn "$CORE/MediaRecord.kt" app/src/main/java/com/localfeed/app/data/SimilarVideoScanner.kt tools/scanner-stubs/*.kt tools/SimilarVideoScannerSmokeTest.kt -include-runtime -d "$KOTLIN_DIR/scanner.jar"
java -jar "$KOTLIN_DIR/scanner.jar"
