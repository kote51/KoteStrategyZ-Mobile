$ErrorActionPreference = 'Stop'

# One-time publisher for Windows. Requires Git, GitHub CLI (gh), and gh auth login.
if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    throw 'Git is not installed or not found in PATH.'
}
if (-not (Get-Command gh -ErrorAction SilentlyContinue)) {
    throw 'GitHub CLI (gh) is not installed. Install it from https://cli.github.com/'
}

 gh auth status | Out-Null
if (-not (Test-Path '.git')) {
    git init
}
git branch -M main
git add .
try {
    git commit -m 'KoteStrategyZ Mobile 0.4.0 engine build recipe'
} catch {
    Write-Host 'Новый коммит не создан (возможно, изменений нет). Продолжаю.'
}

$remote = git remote get-url origin 2>$null
if (-not $remote) {
    gh repo create KoteStrategyZ-Mobile --private --source . --remote origin --push
} else {
    git push -u origin main
}
Write-Host ''
Write-Host 'Готово. Открой GitHub → Actions → KoteStrategyZ Mobile — engine APK.'
Write-Host 'После успешной сборки скачай artifact KoteStrategyZ-Mobile-0.4.0-engine-alpha.'

