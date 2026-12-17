pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("""com\.android.*""")
                includeGroupByRegex("""com\.google.*""")
                includeGroupByRegex("""androidx.*""")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// CodeQL は、コンパイラが動くところを見て解析する。コンパイルの結果がビルドキャッシュから復元されると、
// その Kotlin は解析されないまま成功になるので、CodeQL のビルドではローカルのビルドキャッシュを使わない
// (CodeQL の既定の設定は、Gradle のキャッシュを前の回から復元する)。
if (providers.environmentVariablesPrefixedBy("CODEQL_").get().isNotEmpty()) {
    buildCache {
        local {
            isEnabled = false
        }
    }
}

rootProject.name = "NoxApkManager"
include(":app")
