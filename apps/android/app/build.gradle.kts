plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Full-stack mode runs the real thoughtmesh server, built from this
// repository by the Go toolchain and packaged as a native library
// (libthoughtmesh.so), which is the one place Android lets an app keep a file
// it may execute.
//
//   -PappServer=false             build a thin client only, without Go or Node
//   -PappServerAbis=arm64-v8a,x86_64
//                                 which ABIs get a server (x86_64 is for the
//                                 emulator); arm64-v8a by default
//   -PappGo=/path/to/go           the go command, if it is not on PATH
//   -PappNpm=/path/to/npm         the npm command, if it is not on PATH
//   -PappVersionName=v2026.11.30 -PappVersionCode=30 -PappVersionDate=2026-11
//                                 stamped by the release workflow from
//                                 scripts/version.mjs, so the APK, the
//                                 server inside it and its web client agree
val repoRoot = rootProject.projectDir.resolve("../..").canonicalFile
val withServer = (findProperty("appServer") as String?) != "false"
val serverAbis = ((findProperty("appServerAbis") as String?) ?: "arm64-v8a")
    .split(',').map { it.trim() }.filter { it.isNotEmpty() }
val goCommand = (findProperty("appGo") as String?) ?: "go"
val npmCommand = (findProperty("appNpm") as String?) ?: "npm"
val serverLibs = layout.buildDirectory.dir("generated/thoughtmeshServer/jniLibs")

// GOOS=android where Go supports it without cgo (arm64), as SAND Vault does:
// Thought Mesh has no SQLite and no C anywhere, so the android port builds
// with CGO_ENABLED=0 and reads the system's zone database. The emulator's
// x86_64 has no cgo-free android port, so it gets a static linux binary with
// the zone database built in. Both get DNS and the zone from the app — see
// server/internal/hostenv.
data class GoTarget(val goos: String, val goarch: String, val tags: String)
val goTargets = mapOf(
    "arm64-v8a" to GoTarget("android", "arm64", ""),
    "x86_64" to GoTarget("linux", "amd64", "timetzdata"),
)

android {
    namespace = "io.github.chinmay28.thoughtmesh"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.chinmay28.thoughtmesh"
        // Android 10: scoped storage and MediaStore.Downloads, so saving a
        // download needs no storage permission.
        minSdk = 29
        targetSdk = 35
        // The release's version as the name, its commit count as the code
        // (which only grows, as Android requires of an update).
        versionCode = (findProperty("appVersionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("appVersionName") as String?) ?: "dev"
        buildConfigField("boolean", "HAS_SERVER", withServer.toString())
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the release key when the build is handed one (the
            // release workflow decodes it from the ANDROID_KEYSTORE_* secrets),
            // so every release installs over the last. Without one, the debug
            // key: it sideloads, but it differs from machine to machine, so an
            // APK signed with it never installs over one built elsewhere.
            signingConfig = System.getenv("ANDROID_KEYSTORE")?.takeIf { it.isNotEmpty() }?.let { path ->
                signingConfigs.create("release") {
                    storeFile = file(path)
                    storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotEmpty() } ?: "harbor"
                    keyPassword = System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotEmpty() }
                        ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
                }
            } ?: signingConfigs.getByName("debug")
        }
    }

    sourceSets["main"].jniLibs.srcDir(serverLibs)

    packaging {
        jniLibs {
            // Installed as a file on disk, not mapped from inside the APK:
            // the server is exec'd, not loaded.
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        disable += setOf(
            // Plain HTTP is how Thought Mesh runs on a home network and on
            // 127.0.0.1, and a private CA is how it runs behind TLS at home:
            // both are the point (see network_security_config.xml).
            "InsecureBaseConfiguration",
            "AcceptsUserCertificates",
            // allowBackup is off; there is nothing for fullBackupContent to say.
            "DataExtractionRules",
            // Versions move on purpose, together, not whenever lint notices.
            "GradleDependency",
        )
    }
}

if (withServer) {
    val web = repoRoot.resolve("apps/web")
    val webDist = web.resolve("dist")
    val webdist = repoRoot.resolve("server/cmd/thoughtmesh/webdist")
    // The binary embeds the web client (go:embed of cmd/thoughtmesh/webdist);
    // without it the phone's server would answer the API and nothing else.
    // So build it — Gradle skips this when apps/web is unchanged — and copy it
    // in the way the release workflow and quickstart.sh do.
    val buildWeb = tasks.register<Exec>("buildThoughtmeshWeb") {
        description = "Builds the web client into apps/web/dist (npm run build)"
        workingDir = repoRoot
        inputs.files(fileTree(web) {
            include("src/**", "public/**", "index.html", "package.json", "vite.config.ts", "build-version.ts", "tsconfig.json")
            exclude("**/*.test.ts", "**/*.test.tsx")
        })
        inputs.property("version", (findProperty("appVersionName") as String?) ?: "dev")
        outputs.dir(webDist)
        commandLine(npmCommand, "run", "build", "--workspace", "@thoughtmesh/web")
    }
    val embedWeb = tasks.register<Sync>("embedThoughtmeshWeb") {
        description = "Copies apps/web/dist into server/cmd/thoughtmesh/webdist for go:embed"
        dependsOn(buildWeb)
        from(webDist)
        into(webdist)
        // The README that keeps the directory in git stays.
        preserve { include("README.txt") }
        doFirst {
            if (!webDist.resolve("index.html").isFile) {
                throw GradleException("no web build in $webDist — run `npm ci && npm run build --workspace @thoughtmesh/web` in the repository root")
            }
        }
    }

    val version = (findProperty("appVersionCode") as String?) ?: "0"
    val date = (findProperty("appVersionDate") as String?) ?: ""
    val versionPkg = "github.com/chinmay28/thought-mesh/server/internal/version"
    val server = repoRoot.resolve("server")
    val buildAll = tasks.register("buildThoughtmeshServer")
    for (abi in serverAbis) {
        val target = goTargets[abi] ?: throw GradleException("no Go target for ABI $abi (known: ${goTargets.keys})")
        val out = serverLibs.map { it.file("$abi/libthoughtmesh.so") }
        val task = tasks.register<Exec>("buildThoughtmeshServer-$abi") {
            description = "Builds thoughtmesh for $abi as libthoughtmesh.so"
            dependsOn(embedWeb)
            workingDir = server
            inputs.files(fileTree(server) {
                include("go.mod", "go.sum", "cmd/thoughtmesh/**", "internal/**")
                exclude("**/*_test.go", "**/testdata/**")
            })
            inputs.property("version", version)
            inputs.property("date", date)
            outputs.file(out)
            environment("CGO_ENABLED", "0")
            environment("GOOS", target.goos)
            environment("GOARCH", target.goarch)
            val args = mutableListOf(goCommand, "build", "-trimpath")
            if (target.tags.isNotEmpty()) args += listOf("-tags", target.tags)
            args += listOf(
                "-ldflags=-s -w -X $versionPkg.Patch=$version -X $versionPkg.Date=$date",
                "-o", out.get().asFile.absolutePath,
                "./cmd/thoughtmesh",
            )
            commandLine(args)
        }
        buildAll.configure { dependsOn(task) }
    }
    tasks.named("preBuild") { dependsOn(buildAll) }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.android.material:material:1.12.0")
}
