@echo off
set CSC=C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe
if not exist "%CSC%" set CSC=C:\Windows\Microsoft.NET\Framework\v4.0.30319\csc.exe
"%CSC%" /nologo /codepage:65001 /target:winexe /out:D:\ShabhControl\ShabhControl.exe /reference:System.Windows.Forms.dll /reference:System.Drawing.dll /reference:System.dll /reference:System.Web.Extensions.dll /reference:System.Security.dll /reference:System.IO.Compression.dll /reference:System.IO.Compression.FileSystem.dll D:\ShabhControl\Program.cs D:\ShabhControl\GlossUi.cs D:\ShabhControl\Owner.cs D:\ShabhControl\OwnerUi.cs D:\ShabhControl\MyCloudHome.cs D:\ShabhControl\CloudProfile.cs D:\ShabhControl\GeminiAssistant.cs D:\ShabhControl\WorkshopHelp.cs D:\ShabhControl\SettingsSyncForm.cs D:\ShabhControl\SetupPackager.cs
if %ERRORLEVEL% NEQ 0 (
  echo BUILD_FAILED
  exit /b %ERRORLEVEL%
)
echo BUILD_OK
