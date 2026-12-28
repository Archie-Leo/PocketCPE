param(
  [string]$OutFile = ""
)
# 安全输入 DuckDNS Token：仅在本机 WinForms 掩码窗口输入，使用 Windows DPAPI（当前用户）加密保存。
# 明文不会写入磁盘、不会输出到控制台、不应粘贴到聊天或提交到 Git。
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$p4 = Split-Path $PSScriptRoot -Parent
if (-not $OutFile) { $OutFile = Join-Path $p4 'https\duckdns-token.dpapi' }
$dir = Split-Path $OutFile -Parent
New-Item -ItemType Directory -Force $dir | Out-Null

$form = New-Object System.Windows.Forms.Form
$form.Text = 'PocketCPE - DuckDNS Token 安全输入'
$form.StartPosition = 'CenterScreen'
$form.TopMost = $true
$form.FormBorderStyle = 'FixedDialog'
$form.MaximizeBox = $false
$form.MinimizeBox = $false
$form.ClientSize = New-Object System.Drawing.Size(520, 230)
$form.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10)

$lbl = New-Object System.Windows.Forms.Label
$lbl.Text = "请输入 DuckDNS Token（输入内容以圆点隐藏）。`r`n保存后使用 Windows DPAPI 加密到本机文件，仅当前 Windows 用户可解密；`r`n不会显示在聊天中，也不会进入 Git 仓库。"
$lbl.Location = New-Object System.Drawing.Point(18, 14)
$lbl.Size = New-Object System.Drawing.Size(484, 66)
$form.Controls.Add($lbl)

$tb = New-Object System.Windows.Forms.TextBox
$tb.Location = New-Object System.Drawing.Point(18, 88)
$tb.Size = New-Object System.Drawing.Size(484, 30)
$tb.UseSystemPasswordChar = $true
$tb.MaxLength = 128
$tb.Font = New-Object System.Drawing.Font('Consolas', 12)
$form.Controls.Add($tb)

$lblStatus = New-Object System.Windows.Forms.Label
$lblStatus.Location = New-Object System.Drawing.Point(18, 124)
$lblStatus.Size = New-Object System.Drawing.Size(484, 24)
$lblStatus.ForeColor = [System.Drawing.Color]::DimGray
$lblStatus.Text = '只接受非空且不含空格的 Token。'
$form.Controls.Add($lblStatus)

$btnSave = New-Object System.Windows.Forms.Button
$btnSave.Text = '加密保存'
$btnSave.Location = New-Object System.Drawing.Point(286, 168)
$btnSave.Size = New-Object System.Drawing.Size(104, 34)
$form.Controls.Add($btnSave)

$btnCancel = New-Object System.Windows.Forms.Button
$btnCancel.Text = '取消'
$btnCancel.Location = New-Object System.Drawing.Point(398, 168)
$btnCancel.Size = New-Object System.Drawing.Size(104, 34)
$form.Controls.Add($btnCancel)

$btnSave.Add_Click({
  try {
    $val = $tb.Text.Trim()
    if ($val.Length -lt 16 -or $val -match '\s') {
      [System.Windows.Forms.MessageBox]::Show($form, 'Token 长度为 16 位以上且不能包含空白字符。', '输入无效', 'OK', 'Warning') | Out-Null
      $tb.Focus()
      return
    }
    $sec = ConvertTo-SecureString $val -AsPlainText -Force
    $enc = ConvertFrom-SecureString $sec
    [System.IO.File]::WriteAllText($OutFile, $enc, [System.Text.Encoding]::ASCII)
    try { & attrib.exe +H $OutFile | Out-Null } catch { }
    $lblStatus.Text = '已加密保存到本机（DPAPI）。窗口即将关闭。'
    $tb.Clear()
    $form.Close()
  } catch {
    [System.Windows.Forms.MessageBox]::Show($form, ('保存失败：' + $_.Exception.Message), '错误', 'OK', 'Error') | Out-Null
  }
})
$btnCancel.Add_Click({ $tb.Clear(); $form.Close() })
$form.AcceptButton = $btnSave
$form.CancelButton = $btnCancel
$form.Add_Shown({ $form.Activate(); $tb.Focus() })
[void]$form.ShowDialog()
