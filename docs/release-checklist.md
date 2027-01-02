# Release checklist: hardware tests

These are the checks that only a real phone can answer: what comes out of the speaker
and the headset, what the lock screen lets through, what a reboot and a dead network
do. Everything else is covered by the unit tests and the emulator tests in CI.

Run the list before a release, once per operating system if you can (for example
GrapheneOS and stock Pixel OS). Each case has a short ID so that it can be named in an
issue.

The list works with a phone and nothing else. A script that sets the phone's state
over adb, guides through each case and records the answers is kept outside this
repository: <https://github.com/viktoriasee/KeepAlive/blob/hardware-tests/scripts/hw_test.py>.

## What you need

- The phone under test, with a screen lock (fingerprint, PIN, pattern or password) and an
  Android version that still gets security updates. The list does not cover how older
  versions differ.
- A second phone to call the first one and to receive the alert SMS.
- A blockout (Faraday) bag for the no-service case, or a place known to have no
  reception. Airplane mode does not stand in for it.
- A SIM without a PIN lock for the reboot cases: a locked SIM cannot send an SMS until
  its PIN is entered.
- A Bluetooth headset for the headset cases, and a hearing aid if you can get one. Leave it connected and lying on the
  table, or wear it where a case says so.
- About ten minutes of waiting per case, so plan for half a day.

## Setup

1. Install the build under test. An APK installed by hand may need "Allow restricted
   settings" before SMS and usage access can be granted: tap the blocked switch once,
   close the notice, then open the app info, where the menu at the top right now
   offers it.
2. Enter a test contact only, for example your second phone. The alert SMS is real.
3. Set the check period to 0.17 hours and the waiting time to 10 minutes, the
   shortest values the app accepts. Turn monitoring on.
4. Check that the main screen does not say that monitoring is not possible. Leave the
   app's battery setting at Android's default, "optimised": that is what users have.
   "Restricted" blocks the checks, and "unrestricted" treats the app more kindly than
   a user's phone would.
5. Turn Do Not Disturb off, unless a case asks for it.

## How a case runs

1. Put the phone into the state the case names (ringer mode, volumes, headset).
2. Lock the phone and do not touch it. Touching the screen, even without unlocking,
   changes what is on it when the pre-warning or a call arrives.
3. The pre-warning comes about ten minutes after the phone was last used. If it does
   not, look at the main screen: after an alert has gone out the app switches
   monitoring off by itself.
4. Do what the case says and note what you see and hear.
5. End the case by tapping "I'm OK". If you walk away from a ringing pre-warning, the
   alert goes out after the waiting time.

Note with every result: phone model, operating system and version, app version and
variant, and, for the call cases, the phone app and its version.

## Every release

### Sound

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | State | Expected |
| --- | --- | --- |
| SND-01 | Any | The alarm repeats until the pre-warning is answered. Let it ring for three minutes |
| SND-02 | Silent mode, no headset | Rings on the speaker and vibrates |
| SND-02 | Silent mode, "Sound the 'Are you there?' alarm in silent mode" off | No sound; the pre-warning still appears |
| SND-03 | Normal mode, headset connected | Rings on the speaker and on the headset |
| SND-04 | Silent mode, headset connected | One continuous sound on the speaker and on the headset, without restarts or stutter |
| SND-06 | Alarm volume as low as the phone allows | Still audible. Some phones do not let the alarm volume go to zero; note whether yours does, and what plays at zero |

The speaker and the headset play the same sound, so judge them one after the other:
the speaker with the headset off your ears, the headset with the phone muffled or in
another room.

On Android the speaker follows the alarm volume. The headset depends on the alarm
volume and on the media volume, and is only inaudible when both are low. On the locked
phone only the media volume can be changed by hand.

### Stopping the alarm

Try these while the alarm of a sound case is ringing.

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | Do | Expected |
| --- | --- | --- |
| STP-01 | Press the volume keys | The alarm keeps ringing |
| STP-02 | Pull the notification shade down and close it again, without tapping anything | The alarm keeps ringing |
| STP-02 | Tap the pre-warning's notification | That counts as the answer: the pre-warning and the alarm end, after unlocking if the phone is locked |
| SND-05 | Let another app notify: send yourself a message | The alarm keeps ringing |
| STP-03 | No apps to monitor selected. Unlock the phone | The pre-warning and the sound end at once. No alert SMS follows after the waiting time |
| STP-05 | "Show full-screen 'Are you there?' prompt" off. Let the pre-warning come on the locked phone, then tap its notification | The screen turns on and shows the notification. Its text says what confirms: a tap, and an unlock if the phone asks for one |

### Phone calls

Call the locked phone from the second phone while the pre-warning is ringing. Let it
ring before you touch anything. Voicemail may take the call after a while: call again
whenever you need to.

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | Do | Expected |
| --- | --- | --- |
| KEEP-05 | Let it ring | KeepAlive's alarm stops and its window closes |
| CAL-01 | Look at the screen | The call screen is on top and shows the caller |
| CAL-02 | Answer the call | It opens without unlocking |
| CAL-01 | Hang up | The pre-warning and the alarm come back |
| CAL-03 | Call again, answer, and unlock the phone during the call | KeepAlive's window does not come up over the call. That the call screen goes to the background after the unlock is normal |

If the call is not on top, note what is: the pre-warning, Android's unlock prompt, or
the plain lock screen. Then go back once and once more, and note where each leads.

Whether a call gets to the front depends on the phone app. To tell the phone app from
KeepAlive, repeat the call while another app shows a window over the lock screen: set
an alarm in a clock app, lock the phone, and call while the alarm rings. If the call
behaves the same, the phone app is the cause. Known: Fossify Phone 1.11.1 leaves the
call behind Android's unlock prompt in both situations
([FossifyOrg/Phone#974](https://github.com/FossifyOrg/Phone/issues/974)).

### Setup, on a fresh install

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | Do | Expected |
| --- | --- | --- |
| SET-01 | Tap "Grant permissions" once | The requests follow one another without a second tap |
| SET-02 | Add an SMS contact before any pre-warning has appeared | The SMS permission is requested then. Without it the main screen says that no alert can be sent |
| SET-03 | Finish the setup | The app's battery setting is still "optimised". Note what the app asked about battery or unused apps, if anything |
| SET-04 | Install the APK by hand and grant SMS and usage access | Note whether a permission was blocked and how you found out what to do |
| CON-01 | Add three contacts. Try the largest font size, then landscape | All three are listed in Settings and can be edited and deleted |

### After the waiting time

Do not answer the pre-warning, and let the waiting time run out.

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | State | Expected |
| --- | --- | --- |
| CON-02 | Two enabled contacts and one disabled | Each enabled contact gets exactly one alert SMS, the disabled one none |
| SYS-02 | Airplane mode on before the waiting time runs out, off fifteen minutes later | The alert SMS is sent once the network is back, or the phone says that it failed |
| SYS-02 | Radio on, but no service: put the ringing phone into a blockout bag before the waiting time runs out, and take it out fifteen minutes later | As above |
| SYS-07 | No SIM, or the SIM switched off, Wi-Fi on | Note whether the app says anywhere that no alert SMS can be sent, before and after the waiting time |

Turn monitoring on again afterwards.

### Reboot

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | Do | Expected |
| --- | --- | --- |
| SYS-01 | Monitoring on. Restart the phone and do not unlock it. Wait for the check period | The pre-warning appears and rings before the first unlock |
| SYS-01 | Unlock the phone | The pre-warning is answered and no alert follows |
| SYS-01 | Again: restart, do not unlock, and this time let the waiting time run out as well | The contact gets exactly one alert SMS although the phone was never unlocked. This is the hard case: before the first unlock the phone's storage is still locked |

## Occasionally

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | Do | Expected |
| --- | --- | --- |
| SND-07 | Do Not Disturb on: priority only, alarms only, total silence. One pre-warning each | Note whether the alarm gets through |
| SND-08 | Watch the first seconds of a pre-warning | No double sound |
| CAL-05 | An incoming call in the last five minutes before the alert (with a waiting time of 10 minutes: from minute 6) | KeepAlive does not step aside: the pre-warning stays up and the alarm keeps ringing, so that the alert cannot go out unseen behind a call |
| CAL-05 | An incoming call in the first minutes of the waiting time, answered and kept going | The pre-warning steps aside for the call, and comes back with its alarm during the call, five minutes before the alert |
| STP-04 | In KeepAlive's settings choose one app under "Monitoring Method", instead of "Device Lock/Unlock". Leave the phone's own screen lock as it is. Let the pre-warning come and unlock the phone | The pre-warning stays: with selected apps an unlock is not the answer |
| STP-04 | Then open the selected app, and do not answer the pre-warning | The pre-warning does not end right away. The use of the app is counted when the waiting time runs out: the pre-warning then goes away and no alert is sent |
| KEEP-02 | KeepAlive in a secondary user profile | The notice appears, and use of another profile counts as activity |
| UI-01 | Turn the phone to landscape during the pre-warning | The "I'm OK" button is fully visible |
| SND-09 | A hearing aid paired under Settings > Accessibility > Hearing devices. Let the pre-warning ring. Repeat with Android's audio routing for ringtones and alarms set to the hearing device and to the phone speaker | Note whether the pre-warning is heard in the hearing aid, on the speaker, or both, and how loud |

Hearing aids connect in three ways, and Android treats them differently: classic
Bluetooth (the aid appears like a headset, so the headset cases cover it), ASHA
(Android's own protocol over Bluetooth Low Energy; the aid appears as a hearing device)
and Bluetooth LE Audio. A used aid is enough for the test, also one with a broken
microphone. Not tested so far.

## Recording results

Keep a table like this in the release issue, with what you saw and heard as the
result:

| ID&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp; | GrapheneOS | Pixel OS | Seen and heard |
| --- | --- | --- | --- |
| SND-04 silent mode, headset | pass | pass | speaker and headset, continuous |
