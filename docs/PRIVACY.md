# Privacy and storage

QuickCam requests camera access to take photos and record video. It requests microphone access when video recording first needs audio; recording can continue without audio if permission is denied.

Photos and videos are saved in `DCIM/Mosaic QuickCam` through Android's media library. The app has no `INTERNET` permission, account login, or analytics SDK. If you choose a backup folder through Android's file picker, QuickCam can write backups there using the access you grant. A cloud provider selected in the picker may transfer those files using its own app. Folder backup and live-video backup are optional; live-video backup is off by default.

The **Kept** selection and project metadata are stored on the device. A backup archive can include selected media and project information. The locked camera view limits review to captures made in that locked session.
