; Dodatki do instalatora Tauri (tauri.conf.json → nsis.installerHooks). Plik w UTF-8 z BOM — bez niego NSIS psuje polskie litery.
;
; Strona „Folder z notatkami” po skopiowaniu plików, przed ostatnią. Instalator tylko zapisuje wybór w rejestrze
; (PendingDataDir); dane przenosi aplikacja przy pierwszym uruchomieniu — src/location.rs. Nazwa podfolderu i klucz
; rejestru muszą być takie same jak tam.

!define DATADIR_KEY "Software\${BUNDLEID}"
!define DATADIR_FOLDER "MindsPen-dane"

Var DataDirCurrent
Var DataDirInput
Var DataDirBrowse

!macro NSIS_HOOK_PREFINISHPAGE
  Page custom PageDataDir PageLeaveDataDir

  Function PageDataDir
    ${If} $PassiveMode = 1
      Abort
    ${EndIf}

    ReadRegStr $DataDirCurrent HKCU "${DATADIR_KEY}" "PendingDataDir"
    ${If} $DataDirCurrent == ""
      ReadRegStr $DataDirCurrent HKCU "${DATADIR_KEY}" "DataDir"
    ${EndIf}
    ${If} $DataDirCurrent == ""
      StrCpy $DataDirCurrent "$LOCALAPPDATA\${BUNDLEID}"
    ${EndIf}

    !insertmacro MUI_HEADER_TEXT "Folder z notatkami" "Gdzie trzymać lokalną kopię notatek na tym komputerze?"
    nsDialogs::Create 1018
    Pop $0
    ${If} $0 == error
      Abort
    ${EndIf}

    ${NSD_CreateLabel} 0 0 100% 30u "Aplikacja działa także bez internetu, bo trzyma na komputerze kopię wszystkich notatek. Zwykle wystarczy folder domyślny. Możesz wskazać inny, np. na większym dysku."
    Pop $0
    ${NSD_CreateText} 0 38u 78% 12u "$DataDirCurrent"
    Pop $DataDirInput
    ${NSD_CreateButton} 80% 37u 20% 14u "Przeglądaj..."
    Pop $DataDirBrowse
    ${NSD_OnClick} $DataDirBrowse DataDirBrowseClick
    ${NSD_CreateLabel} 0 60u 100% 42u "Nie wybieraj dysku sieciowego ani folderu OneDrive lub Dysku Google — mogłyby uszkodzić bazę.$\r$\n$\r$\nJeśli masz już notatki w innym folderze, aplikacja przeniesie je przy pierwszym uruchomieniu. Folder można też zmienić później w menu aplikacji."
    Pop $0
    nsDialogs::Show
  FunctionEnd

  Function DataDirBrowseClick
    ${NSD_GetText} $DataDirInput $0
    nsDialogs::SelectFolderDialog "Gdzie trzymać notatki na tym komputerze?" "$0"
    Pop $0
    ${If} $0 != error
    ${AndIf} $0 != ""
      Call DataDirAddFolder
      ${NSD_SetText} $DataDirInput "$0"
    ${EndIf}
  FunctionEnd

  ; $0: wskazany folder → folder z danymi w środku (D:\Notatki → D:\Notatki\MindsPen-dane); domyślny bez zmian
  Function DataDirAddFolder
    StrCpy $1 $0 1 -1
    ${If} $1 == "\"
      StrCpy $0 $0 -1
    ${EndIf}
    ${GetFileName} "$0" $1
    ${If} $1 != "${DATADIR_FOLDER}"
    ${AndIf} $0 != "$LOCALAPPDATA\${BUNDLEID}"
      StrCpy $0 "$0\${DATADIR_FOLDER}"
    ${EndIf}
  FunctionEnd

  Function PageLeaveDataDir
    ${NSD_GetText} $DataDirInput $0
    ${If} $0 == ""
      StrCpy $0 "$LOCALAPPDATA\${BUNDLEID}"
    ${EndIf}
    Call DataDirAddFolder

    ; Bez zmiany — nic do zrobienia
    ReadRegStr $1 HKCU "${DATADIR_KEY}" "DataDir"
    ${If} $1 == ""
      StrCpy $1 "$LOCALAPPDATA\${BUNDLEID}"
    ${EndIf}
    ${If} $0 == $1
      DeleteRegValue HKCU "${DATADIR_KEY}" "PendingDataDir"
      Return
    ${EndIf}

    ; Najczęstsze pomyłki od razu; resztę sprawdza aplikacja (location.rs)
    StrCpy $1 $0 2 1
    ${If} $1 != ":\"
      MessageBox MB_ICONEXCLAMATION "Podaj pełną ścieżkę folderu na dysku tego komputera, np. D:\Notatki."
      Abort
    ${EndIf}
    StrCpy $1 $0 3
    System::Call 'kernel32::GetDriveTypeW(w r1) i .r2'
    ${If} $2 = 4
      MessageBox MB_ICONEXCLAMATION "Baza nie może leżeć na dysku sieciowym. Wybierz folder na dysku tego komputera."
      Abort
    ${EndIf}
    ReadEnvStr $1 "OneDrive"
    ${If} $1 != ""
      StrLen $2 "$1\"
      StrCpy $3 "$0\" $2
      ${If} $3 == "$1\"
        MessageBox MB_ICONEXCLAMATION "Ten folder synchronizuje OneDrive, co mogłoby uszkodzić bazę. Wybierz zwykły folder — notatki i tak synchronizują się przez serwer."
        Abort
      ${EndIf}
    ${EndIf}
    ${IfNot} ${FileExists} "$0\*.*"
      ClearErrors
      CreateDirectory "$0"
      ${If} ${Errors}
        MessageBox MB_ICONEXCLAMATION "Nie da się utworzyć folderu:$\r$\n$0"
        Abort
      ${EndIf}
      RMDir "$0" ; folder utworzy aplikacja
    ${EndIf}

    WriteRegStr HKCU "${DATADIR_KEY}" "PendingDataDir" "$0"
  FunctionEnd
!macroend

!macro NSIS_HOOK_POSTUNINSTALL
  ; „Usuń dane aplikacji”: także notatki w wybranym przez użytkownika folderze (domyślny usuwa szablon Tauri).
  ; Tylko nasz podfolder; sam folder — gdy został pusty. Bez tej opcji ustawienie zostaje dla ponownej instalacji.
  ${If} $DeleteAppDataCheckboxState = 1
  ${AndIf} $UpdateMode <> 1
    ReadRegStr $0 HKCU "${DATADIR_KEY}" "DataDir"
    ${If} $0 != ""
      RMDir /r "$0\EBWebView"
      RMDir "$0"
    ${EndIf}
    DeleteRegKey HKCU "${DATADIR_KEY}"
  ${EndIf}
!macroend
