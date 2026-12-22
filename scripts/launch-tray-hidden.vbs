Set fso = CreateObject("Scripting.FileSystemObject")
Set sh = CreateObject("WScript.Shell")
scriptsDir = fso.GetParentFolderName(WScript.ScriptFullName)
projectDir = fso.GetParentFolderName(scriptsDir)
ps1 = fso.BuildPath(scriptsDir, "tray-launcher.ps1")
extra = ""
For Each arg In WScript.Arguments
    If LCase(arg) = "-noelevate" Then
        extra = " -NoElevate"
    End If
Next
sh.Run "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File """ & ps1 & """ -ProjectDir """ & projectDir & """" & extra, 0, False
