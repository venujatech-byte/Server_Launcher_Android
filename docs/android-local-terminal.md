# Local terminal feasibility

The SSH terminal and the local Android command console are different. The SSH tabs run programs on an already verified remote host. The local console runs selected checks on this phone without root, Termux, or SSH. It is not an interactive POSIX shell, a Linux distribution, or a package manager.

## Check a stock Android phone

In **This phone → Runtime → Android command console**, enter and review each command separately:

1. **pipe-check** tests two fixed input lines and one fixed reply from the stock Android shell, through ordinary process pipes. No typed shell input or command is passed through. If unavailable, the phone's runtime or policy may block this shell path.
2. **pty-check** checks whether the isolated process can open both ends of a PTY without launching a program. A result that mentions an unavailable slave is different from denial of process creation. A successful PTY probe does not prove process attachment, job control, or cleanup.

Report the Android version and the result of each check, not logs, account data, keys, or system paths.

## Why both checks matter

Android's isolated service runs without launcher permissions. It is private to this app, does not receive storage grants or credential descriptors, and has no fallback to the launcher's UID. [Android Service manifest docs](https://developer.android.com/guide/topics/manifest/service-element#isolated) describe this isolation. The app's numeric UID and Binder sender checks remain required.

Stock policy is version-dependent: [Android 14 AOSP](https://android.googlesource.com/platform/system/sepolicy/+/android14-release/private/app.te) and [Android 16 AOSP](https://android.googlesource.com/platform/system/sepolicy/+/android16-release/private/app.te) differ in isolated-app execution allowances. A portable Java ProcessBuilder API does not guarantee an OEM or Android release will allow the process. Default PTY access and the activity lifecycle do not, by themselves, prove an arbitrary child process tree will terminate.

If pipes work, a future no-PTY command shell could be considered only after proving isolation and cancellation of every descendant on stock Android. If PTY access also works, terminal attachment and job control still need device testing. On platforms that deny native shell execution, an app-owned isolated interpreter could provide a limited local command language, not a substitute for device shell or Termux package support.
