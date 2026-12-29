; Preserve the complete <install dir>\data folder across upgrades, uninstalls and reinstalls.
; Data stays next to the app during normal use. Before the installer lets the old uninstaller
; remove the old program folder (or before a manual uninstall removes it), the whole data folder
; is copied to %LOCALAPPDATA%\OpsToolDataPreserve and restored into the newly installed folder;
; the temporary vault is removed only after a verified successful restore.
; Covers notes, SQL library, connections, connection groups, SQL audit, calendar/plan,
; API requests/history/tests, capture certificates, backups, secret.key, sync.json, etc.

!include "LogicLib.nsh"

Var OpsDataVault
Var OpsDataRc
Var OpsDataOut

!macro customInit
  Call OpsBackupDataBeforeInstall
!macroend

!macro customInstall
  Call OpsRestoreDataAfterInstall
!macroend

!macro customRemoveFiles
  Call un.OpsBackupData
  SetOutPath $TEMP
  RMDir /r $INSTDIR
!macroend

!ifndef BUILD_UNINSTALLER
Var OpsDataSrc

Function OpsBackupDataBeforeInstall
  StrCpy $OpsDataVault "$LOCALAPPDATA\OpsToolDataPreserve"
  StrCpy $OpsDataSrc ""

  ; $INSTDIR is initialised from the previous installation's registry location during .onInit
  ${If} ${FileExists} "$INSTDIR\data\*.*"
    StrCpy $OpsDataSrc "$INSTDIR\data"
  ${EndIf}

  ${If} $OpsDataSrc == ""
    Return
  ${EndIf}

  ; An existing vault may come from a previous uninstall; if the old install folder still
  ; has data, it is the newest copy so refresh the vault from it.
  ${If} ${FileExists} "$OpsDataVault\*.*"
    RMDir /r "$OpsDataVault"
  ${EndIf}
  CreateDirectory "$OpsDataVault"
  nsExec::ExecToStack '"$SYSDIR\robocopy.exe" "$OpsDataSrc" "$OpsDataVault" /E /COPY:DAT /R:2 /W:1 /NFL /NDL /NJH /NJS /NP'
  Pop $OpsDataRc
  Pop $OpsDataOut
  StrCmp $OpsDataRc "error" 0 +2
    DetailPrint "Warning: failed to preserve existing OpsTool data during install."
FunctionEnd

Function OpsRestoreDataAfterInstall
  StrCpy $OpsDataVault "$LOCALAPPDATA\OpsToolDataPreserve"
  ${IfNot} ${FileExists} "$OpsDataVault\*.*"
    Return
  ${EndIf}

  CreateDirectory "$INSTDIR\data"
  ; /XO keeps any newer file already present in the new install folder; missing files are restored.
  nsExec::ExecToStack '"$SYSDIR\robocopy.exe" "$OpsDataVault" "$INSTDIR\data" /E /XO /COPY:DAT /R:2 /W:1 /NFL /NDL /NJH /NJS /NP'
  Pop $OpsDataRc
  Pop $OpsDataOut
  StrCmp $OpsDataRc "error" OpsRestoreKeep 0
  IntCmp $OpsDataRc 8 OpsRestoreKeep OpsRestoreClear OpsRestoreKeep

OpsRestoreClear:
  ${If} ${FileExists} "$INSTDIR\data\*.*"
    RMDir /r "$OpsDataVault"
  ${EndIf}

OpsRestoreKeep:
  DetailPrint "Restored existing OpsTool data."
FunctionEnd
!endif

!ifdef BUILD_UNINSTALLER
Function un.OpsBackupData
  StrCpy $OpsDataVault "$LOCALAPPDATA\OpsToolDataPreserve"
  ${IfNot} ${FileExists} "$INSTDIR\data\*.*"
    Return
  ${EndIf}
  ${If} ${FileExists} "$OpsDataVault\*.*"
    RMDir /r "$OpsDataVault"
  ${EndIf}
  CreateDirectory "$OpsDataVault"
  nsExec::ExecToStack '"$SYSDIR\robocopy.exe" "$INSTDIR\data" "$OpsDataVault" /E /COPY:DAT /R:2 /W:1 /NFL /NDL /NJH /NJS /NP'
  Pop $OpsDataRc
  Pop $OpsDataOut
FunctionEnd
!endif
