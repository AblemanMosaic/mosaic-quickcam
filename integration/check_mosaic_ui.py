"""Compile QuickCam's declared controls with the inherited Mosaic UI compiler.

This is a source model check, not an Android runtime adapter or Headless offer.
"""
import argparse
import json
import sys
from pathlib import Path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler-source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    root = Path(__file__).resolve().parents[1]
    declaration = root / "integration" / "mosaic-ui-application.json"
    application = json.loads(declaration.read_text(encoding="utf-8"))
    def descendants(node):
        yield node
        for child in node.get("children", []):
            yield from descendants(child)
    by_id = {node["node_id"]: node for node in descendants(application["tree"])}
    if by_id["capture.mode"]["props"].get("policy_commands") != [1, 4, 5, 7, 8] \
            or by_id["capture.mode"]["props"].get("merged_counts") != [3, 7, 10, 20, 30] \
            or by_id["capture.mode"]["props"].get("merged_output_count") != 1 \
            or by_id["capture.interval"]["props"].get("policy_command") != 6 \
            or by_id["video.toggle"]["props"].get("policy_command_when_starting") != 3 \
            or by_id["camera.status"]["props"].get("capacity_binding") != "remainingCapacity" \
            or by_id["camera.status"]["props"].get("capacity_layout") != "RIGHT_OF_STATUS" \
            or by_id["review.scope"]["props"].get("values") != ["Now", "Gallery", "Kept"] \
            or by_id["review.scope"]["props"].get("gallery_load") != "AFTER_FIRST_PREVIEW_BACKGROUND" \
            or by_id["review.scope"]["props"].get("thumbnail_prewarm_count") != 12 \
            or by_id["review.scope"]["props"].get("kept_tile_border") != "NONE" \
            or by_id["review.filter"]["props"].get("expanded_filter_pages") != "CACHED_PER_SCOPE" \
            or by_id["review.filter"]["props"].get("predraw_photo_video_after_all") is not True \
            or by_id["capture.mode"]["props"].get("capture_modes") != ["Single", "Burst", "Interval", "Stop Motion", "Merged Burst"] \
            or by_id["capture.mode"]["props"].get("initial_icon") != "CAMERA" \
            or by_id["capture.mode"]["props"].get("hud_binding") != "hudCountButton" \
            or by_id["capture.shutter"]["props"].get("regular_label") != "Take Photo" \
            or by_id["capture.shutter"]["props"].get("volume_key_context") != "CAMERA_ONLY" \
            or by_id["quickcam.review"]["props"].get("volume_keys") != "MUSIC_VOLUME" \
            or by_id["quickcam.project.editor"]["props"].get("volume_keys") != "MUSIC_VOLUME" \
            or by_id["video.toggle"]["props"].get("regular_label") != "Start Video" \
            or by_id["camera.hud"]["props"].get("layout") != "OPAQUE_EDGE_BUTTONS_TOP_HALF" \
            or by_id["camera.hud"]["props"].get("mode_controls") != {
                "Single": ["photo_quality", "video_quality", "grid", "close"],
                "Burst": ["photo_quality", "video_quality", "count", "grid", "close"],
                "Interval": ["photo_quality", "video_quality", "count", "spacing", "grid", "close"],
                "Stop Motion": ["photo_quality", "video_quality", "open_project", "new_project", "opacity", "close"],
                "Merged Burst": ["photo_quality", "video_quality", "count", "grid", "close"],
            }:
        raise AssertionError("Mosaic UI controls are not bound to the shared policy commands")
    if by_id["review.gallery.position"]["props"].get("positions") != ["Camera", "Strip", "Gallery"] \
            or by_id["review.gallery.position"]["props"].get("initial") != "Strip" \
            or by_id["review.gallery.position"]["props"].get("drag_feedback") != "TRACKS_POINTER" \
            or by_id["review.gallery.position"]["props"].get("strip_drag_area") != "EXCLUDES_ACTION_BUTTONS" \
            or by_id["review.gallery.position"]["props"].get("full_gallery_pull") != "TOP_HEADER_AT_ANY_SCROLL" \
            or by_id["review.gallery.position"]["props"].get("blank_gallery_pull") != "WHEN_GRID_FITS" \
            or by_id["review.gallery.position"]["props"].get("media_scroll_precedence") != "CONTENT_SCROLL" \
            or by_id["review.gallery.position"]["props"].get("first_open") != "PREWARM_AND_DEFER_RENDER_UNTIL_SETTLED" \
            or by_id["review.gallery.position"]["props"].get("preserve_unchanged_gallery") is not True \
            or by_id["review.gallery.position"]["props"].get("back_from_full") != "STRIP" \
            or by_id["review.gallery.position"]["props"].get("back_from_strip_or_camera") != "QUIT_CONFIRMATION" \
            or by_id["review.gallery.position"]["props"].get("quit_dialog") != ["Mosaic QuickCam", "Quit", "Cancel"] \
            or by_id["review.gallery.position"]["props"].get("quit_dialog_style") != "CENTERED_CAMERA_CARD" \
            or by_id["review.gallery.position"]["props"].get("compact_icon_orientation") != "ANIMATED_UPRIGHT" \
            or by_id["review.gallery.position"]["props"].get("secure_launch") != "CAMERA_OR_NOW_STRIP_ONLY" \
            or by_id["review.gallery.position"]["props"].get("unlock_transition") != "ADD_FULL_CONTROLS_AND_LOAD_RECENT" \
            or by_id["capture.shutter"]["props"].get("orientation_source") != "DEVICE_SENSOR_WITH_DISPLAY_FALLBACK" \
            or by_id["capture.shutter"]["props"].get("photo_icon_orientation") != "ANIMATED_UPRIGHT" \
            or by_id["video.toggle"]["props"].get("orientation_at_start") != "DEVICE_SENSOR_WITH_DISPLAY_FALLBACK":
        raise AssertionError("Gallery position model differs from Android controls")
    if by_id["review.filter"]["props"].get("values") != ["All", "Photo", "Video", "Single Shot", "Burst", "Interval", "Stop Motion", "Merged Burst", "Albums"] \
            or by_id["review.project.gallery"]["props"].get("project_kinds") != ["BURST", "INTERVAL", "STOP_MOTION", "ALBUM"] \
            or by_id["review.project.gallery"]["props"].get("member_visibility") != "GROUPED_TILE" \
            or by_id["review.project.gallery"]["props"].get("persistent_catalog") != "quickcam-projects.json" \
            or by_id["review.project.gallery"]["props"].get("secure_launch") != "CURRENT_SESSION_ONLY" \
            or by_id["review.project.gallery"]["props"].get("video_badge_style") != "THUMBNAIL_OVERLAY" \
            or by_id["camera.hud.opacity"]["props"].get("gesture") != "VERTICAL_DRAG_LIVE" \
            or by_id["review.project.loop"]["props"].get("initial") is not True \
            or by_id["quickcam.project.editor"]["props"].get("draft_persistence") != "SAVE_DISCARD_CANCEL_ON_EXIT" \
            or by_id["quickcam.review"]["props"].get("unified_media_preview") is not True:
        raise AssertionError("Project gallery declaration differs from Android")
    activity = (root / "app/src/main/java/com/mosaic/quickcam/QuickCamActivity.java").read_text(encoding="utf-8")
    project_editor = (root / "app/src/main/java/com/mosaic/quickcam/ProjectEditorView.java").read_text(encoding="utf-8")
    sequence_preview = (root / "app/src/main/java/com/mosaic/quickcam/SequencePreviewView.java").read_text(encoding="utf-8")
    project_catalog = (root / "app/src/main/java/com/mosaic/quickcam/QuickCamProjects.java").read_text(encoding="utf-8")
    bindings = {
        "camera.switch": "useFront = !useFront;",
        "review.scope": "private void selectScope(int scope)",
        "backup.file.export": "chooseBackupDocument(false); return true;",
        "backup.file.restore": "chooseBackupDocument(true); return true;",
        "backup.folder.choose": "chooseBackupFolder(); return true;",
        "backup.folder.export": "backupKeptToFolder(); return true;",
        "backup.folder.disconnect": "disconnectBackupFolder(); return true;",
        "backup.live.toggle": 'getPreferences(0).edit().putBoolean("live_video_backup", enabled).apply();',
        "backup.live.restore": "restoreLatestLiveVideo(); return true;",
        "review.gallery.position": "private void setGalleryPosition(int position)",
        "review.filter": "private void showFilterMenu()",
        "camera.status": "private void updateCapacityEstimate()",
        "capture.shutter": "private void captureShutter()",
        "capture.mode": "private void chooseBurstLength(int count)",
        "video.toggle": "this::toggleVideo",
        "video.pause": "this::toggleRecordingPause",
        "review.previous": 'button("Previous"',
        "review.next": 'button("Next"',
        "review.keep": '"Mark as Keep"',
        "review.close": 'button("Close"',
        "review.video.play": 'button("Play", "Play video"',
        "review.video.pause": 'button("Pause", "Pause video playback"',
        "review.video.stop": 'button("Stop", "Stop video playback"',
        "camera.preview.focus": "private void tapToFocus(float x, float y)",
        "camera.hud.toggle": "private void installPreviewTouch()",
        "camera.photo.quality": 'hudPhotoButton = hudControl(',
        "camera.video.quality": 'hudVideoButton = hudControl(',
        "capture.interval": "private void startInterval()",
        "camera.grid": "hudGridButton = hudControl(",
        "capture.motion.preview": "private void showMotionPreview()",
        "capture.motion.new": "private void newStopMotionProject()",
        "camera.hud.close": 'hudCloseButton = hudControl(',
        "camera.hud.opacity": "private void setGhostOpacity(float value, boolean persist)",
        "review.project.preview.play": 'button("Play", "Play project preview"',
        "review.project.preview.stop": 'button("Stop", "Stop project preview"',
        "review.edit.open": "private void showEditor(Uri uri)",
        "review.edit.crop": 'button("Crop: Full"',
        "review.edit.rotate": 'button("Rotate ↻"',
        "review.edit.look": 'button("Look: Original"',
        "review.edit.save": 'saveDerived(fromFrame(result), "EDIT_")',
        "review.edit.cancel": "private void closeEditor()",
        "review.project.open": "private void showProjectEditor(String projectId, Uri uri)",
        "review.album.create": "projects.createAlbum(name.getText().toString(), first, second)",
        "review.album.add": "projects.addToAlbum(projectId, photo)",
    }
    for operation, source_text in bindings.items():
        if source_text not in activity:
            raise AssertionError(f"Android source binding missing for {operation}")
    project_bindings = {
        "review.project.play": "private void play()",
        "review.project.pause": "private void pause()",
        "review.project.loop": "private void toggleLoop()",
        "review.project.timing": "private void showTimingMenu()",
        "review.project.frame_menu": "private void showFrameMenu(View anchor, int index)",
        "review.project.seek": "seek.setOnSeekBarChangeListener",
        "review.project.save": 'setPositiveButton("Save"',
        "review.project.discard": 'setNeutralButton("Discard"',
        "review.project.cancel_exit": 'setNegativeButton("Cancel"',
    }
    for operation, source_text in project_bindings.items():
        if source_text not in project_editor:
            raise AssertionError(f"Project editor binding missing for {operation}")
    if 'new AtomicFile(' not in project_catalog or 'Project move(String id, int from, int to)' not in project_catalog:
        raise AssertionError("Persistent project catalog and reorder binding missing")
    if 'Project saveDraft(String id, List<Uri> frames, int frameMs)' not in project_catalog \
            or 'private boolean hasUnsavedChanges()' not in project_editor:
        raise AssertionError("Project draft save and dirty-exit binding missing")
    if 'private void promoteSecureGalleryIfUnlocked()' not in activity or 'keyguard.isDeviceLocked()' not in activity:
        raise AssertionError("Authenticated unlock transition missing")
    if 'private boolean volumeKeysUseShutter()' not in activity \
            or 'setVolumeControlStream(AudioManager.STREAM_MUSIC)' not in activity \
            or 'audio.adjustStreamVolume(AudioManager.STREAM_MUSIC' not in activity \
            or 'if (event.getRepeatCount() == 0 && volumeKeysUseShutter())' not in activity:
        raise AssertionError("Camera-only shutter key or media-volume routing missing")
    if 'private void prewarmExpandedGallery()' not in activity or 'showReview(entry.uri);' not in activity:
        raise AssertionError("Prewarmed gallery and unified review binding missing")
    if 'private void installExpandedHeaderDrag(View target)' not in activity \
            or 'private void installEmptyExpandedDrag(View target, ScrollView scroll)' not in activity \
            or 'scroll.canScrollVertically(1) || scroll.canScrollVertically(-1)' not in activity \
            or 'fullGalleryAtTop()' in activity or 'gallery_open_render_ms=' not in activity:
        raise AssertionError("Top-header gallery drag or open timing binding missing")
    if 'private boolean loopOn = true;' not in project_editor or 'void play()' not in sequence_preview \
            or 'void stop()' not in sequence_preview or 'Keep the previous image visible' not in sequence_preview:
        raise AssertionError("Looped editor and non-blank sequence preview bindings missing")
    sys.path.insert(0, str(args.compiler_source.resolve()))
    from mosaic_ui.model import validate_tree
    from mosaic_ui.plan import compile_plan, declaration_sources_from_json, validate_plan

    tree_check = validate_tree(application["tree"], set(application["declared_operation_ids"]))
    sources = declaration_sources_from_json(declaration, application, relative_to=root)
    payload = {"application": application, "declaration_sources": sources, "authority_effect": "NONE"}
    plan = compile_plan(payload)
    validate_plan(payload, plan)
    if plan["plan_origin"] != "COMPILED" or plan["declaration_count"] != tree_check["node_count"]:
        raise AssertionError("QuickCam declaration was not fully compiled from its exact source")
    if set(tree_check["operation_references"]) != (set(bindings) - {"camera.status"}) | set(project_bindings):
        raise AssertionError("QuickCam declaration and Android source bindings differ")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(plan, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print(json.dumps({
        "disposition": "PASS_LOCAL_CANDIDATE",
        "application_id": application["application_id"],
        "node_count": tree_check["node_count"],
        "operation_references": tree_check["operation_references"],
        "plan_origin": plan["plan_origin"],
        "source_map_root": plan["source_map_root"],
        "plan_commitment": plan["commitment"],
        "authority_effect": "NONE",
    }, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
