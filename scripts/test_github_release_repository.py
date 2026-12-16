from pathlib import Path

root = Path(__file__).resolve().parents[1]
repo = root / "android-adapter/src/main/kotlin/com/kotestrategyz/android"
client = (repo / "KszGitHubReleaseRepository.kt").read_text(encoding="utf-8")
activity = (repo / "AmneziaWgActivity.kt").read_text(encoding="utf-8")

required_client = [
    "https://api.github.com/repos/kote51/KoteStrategyZ-Mobile/releases?per_page=100",
    "connectTimeout = 8_000",
    "readTimeout = 8_000",
    "MAX_RESPONSE_BYTES = 2 * 1024 * 1024",
    "instanceFollowRedirects = false",
    "item.optBoolean(\"draft\", true)",
    "item.optBoolean(\"prerelease\", false)",
    "ReleaseChannel.PREVIEW",
    "ReleaseChannel.STABLE",
    "sha256Pattern.matchEntire",
    "GITHUB_RATE_LIMITED",
    "GITHUB_TIMEOUT",
    "connection.disconnect()",
]
for token in required_client:
    assert token in client, f"Missing GitHub Releases safety/selection contract: {token}"

assert "browser_download_url" not in client, "Remote download URLs must not be persisted or used in this read-only stage"
assert "HttpURLConnection" in client and "HttpsURLConnection" in client
assert "MAX_RELEASES = 50" in client and "MAX_ASSETS_PER_RELEASE = 100" in client

required_ui = [
    "Проверить опубликованные релизы",
    "withContext(Dispatchers.IO)",
    "KszGitHubReleaseRepository.fetch(selectedUpdateChannel())",
    "showPublishedReleasesDialog",
    "SHA-256 не опубликован",
    "release.releasePageUrl",
]
for token in required_ui:
    assert token in activity, f"Missing release history UI contract: {token}"

print("GitHub Releases read-only repository and UI contract checks passed.")
