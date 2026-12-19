# Mobile playback regression checks

Run on an iPhone and an Android phone with a series that has both sub and dub editions. Record the build, OS, provider, episode, edition and any error message. Keep signed stream URLs and session tokens out of reports.

## Downloads and playback

1. Save the same episode in each available edition. Check that saving one never changes the other edition's progress or completion state.
2. Save a regular catalog episode as a control. Interrupt the network during transfer, restore connectivity and resume. Confirm the finished item plays past the interruption point.
3. Enable airplane mode, disable Wi-Fi and relaunch. Open each completed item from Downloads, seek near the end and confirm the audio matches the selected edition. Check subtitles separately for sources with external captions.
4. Delete one edition and play the other again. A missing file should lead to a clear recovery action. An unsupported source should never appear as a completed item.

## iOS foreground recovery

Start playback and return to browsing. Lock the phone for five minutes, change networks and unlock. Search for an uncached title, open its details and start playback. Repeat three times without force quitting. Confirm that a single tap opens one player, progress updates once and downloads still respond. Repeat while a transfer is active.

## Android episode navigation

Use a series with more than 100 episodes. Jump to the first and last available episodes, cross a range boundary and try a missing number. Check the selected episode after changing edition and returning from playback. Repeat with large text, the keyboard open and TalkBack enabled. Verify that selecting a download action never starts playback.
