# Resource inventory

5 jars; the Feature pattern selects 13 entries, 486 bytes.

## Jars

| Jar | Bytes | SHA-256 | Entries | Feature-selected | Feature-selected bytes |
|---|---|---|---|---|---|
| `angle-9.9.9.jar` | 1083 | `dd6a66e4210b5604d4a4bade54f15f0811c59af96b06b9e6ba7b7e46bd5c5e9d` | 6 | 0 | 0 |
| `app-1.0.jar` | 1994 | `44be558d4750bd1e0aea23fcc5d0c91057682311bffd6d52cdcda44bf45c18fc` | 11 | 4 | 29 |
| `skiko-awt-runtime-linux-arm64-9.9.9.jar` | 376 | `15e3f6f5e7d4ab8e5f3babad47ab79426bbbb016e83b18836d5ff89a25a0f6f5` | 2 | 2 | 96 |
| `skiko-awt-runtime-macos-arm64-9.9.9.jar` | 884 | `5675488dde54a2d1974c9884de4313c1cf50185deb9688f588800ccde8f6a0ce` | 5 | 4 | 192 |
| `skiko-awt-runtime-windows-x64-9.9.9.jar` | 675 | `6d7ad0ebf15f83ae15719376855280f367ac55cad6c44eb22995e7f2839c6cde` | 4 | 3 | 169 |

## Feature-selected native libraries, checksums and data

| Jar | Entry | Kind | Bytes | SHA-256 | Name target | Binary header | Note |
|---|---|---|---|---|---|---|---|
| `skiko-awt-runtime-linux-arm64-9.9.9.jar` | `libskiko-linux-arm64.so` | native-library | 32 | `a9ab0e3f184b086a69259260a046ef631c7dc5b83e5fffbec218db51ec844ad5` | linux/arm64 | elf arm64 |  |
| `skiko-awt-runtime-linux-arm64-9.9.9.jar` | `libskiko-linux-arm64.so.sha256` | checksum | 64 | `759c9303c6403725a36521b51c3fec94b86e27397d2a640a7a003c3e859593fd` | linux/arm64 |  | matches library |
| `skiko-awt-runtime-macos-arm64-9.9.9.jar` | `libskiko-macos-arm64.dylib` | native-library | 32 | `3494872239b72e19f0a15250ffac9f3e39b8c69a1624beee60bcfea495a5e331` | macos/arm64 | mach-o arm64 |  |
| `skiko-awt-runtime-macos-arm64-9.9.9.jar` | `libskiko-macos-arm64.dylib.sha256` | checksum | 64 | `c8ec1fa0f6c079fa69ef8b15cd258e03272d474581f34b54bf23a904cce8aea0` | macos/arm64 |  | matches library |
| `skiko-awt-runtime-macos-arm64-9.9.9.jar` | `libskiko-macos-x64.dylib` | native-library | 32 | `7102c73655d6a49c0efefc128f58796d89a232c1ec09d758a6ff26bfa8a9d778` | macos/x64 | mach-o x64 |  |
| `skiko-awt-runtime-macos-arm64-9.9.9.jar` | `libskiko-macos-x64.dylib.sha256` | checksum | 64 | `60e05bd1b195af2f94112fa7197a5c88289058840ce7c6df9693756bc6250f55` | macos/x64 |  | DOES NOT match library |
| `skiko-awt-runtime-windows-x64-9.9.9.jar` | `icudtl.dat` | icu-data | 17 | `19ec9fc5822ce3cea110f2e6093cd031d6a3d03c4f691b66a68fbfdc3e3c3673` |  |  |  |
| `skiko-awt-runtime-windows-x64-9.9.9.jar` | `skiko-windows-x64.dll` | native-library | 88 | `b2f530b810fe5800d16824e9999c9fd543454bc71a6f2f8e757ef9d23ef849f4` | windows/x64 | pe x64 |  |
| `skiko-awt-runtime-windows-x64-9.9.9.jar` | `skiko-windows-x64.dll.sha256` | checksum | 64 | `4992b2769b6ad50ac02a9deda952b5313a31103244bf2f9f43dd7a39e053b573` | windows/x64 |  | matches library |

## Compose resource groups

| Jar | Package | Directory | Qualifiers | Files | Bytes |
|---|---|---|---|---|---|
| `app-1.0.jar` | `app.generated.resources` | `drawable` |  | 1 | 9 |
| `app-1.0.jar` | `app.generated.resources` | `drawable-dark` | dark | 1 | 9 |
| `app-1.0.jar` | `app.generated.resources` | `font` |  | 1 | 4 |
| `app-1.0.jar` | `app.generated.resources` | `values-fr-rCA` | fr, rCA | 1 | 7 |

## Native libraries the Feature pattern does not select

| Jar | Entry | Kind | Bytes | SHA-256 | Binary header | Note |
|---|---|---|---|---|---|---|
| `angle-9.9.9.jar` | `libEGL.dll` | native-library | 88 | `0fb348a30c6f90ada8d7e5478ca953672c156e5cbe91cf98bc78f18acde90094` | pe arm64 |  |
| `angle-9.9.9.jar` | `libEGL.dll.sha256` | checksum | 64 | `27191cf7c6e50a4d75b4c84221fed308fdf0a17149d7f4541e4ab5545d2f0b1d` |  | matches library |
| `angle-9.9.9.jar` | `libGLESv2.dll.sha256` | checksum | 65 | `88095ece32a68a2c42cce91e501e931f5eeba2820b959cb8da99abe1700c4150` |  | library not in jar |
| `angle-9.9.9.jar` | `natives/libuniversal.dylib` | native-library | 48 | `505b078ae37cd481e440c4f9c11aa64033778625509835bded8f8bca2a410cf5` | mach-o-universal arm64+x64 |  |

## META-INF/services

| Jar | Service | Providers |
|---|---|---|
| `app-1.0.jar` | `com.example.Spi` | `com.example.FirstImpl`<br>`com.example.SecondImpl` |

## .properties families

| Jar | Family | Locales | Bytes |
|---|---|---|---|
| `app-1.0.jar` | `config/build_id` | (root) | 5 |
| `app-1.0.jar` | `messages` | (root), de, pt_BR | 34 |
| `app-1.0.jar` | `odd/na\|me's` | (root) | 4 |

## Native Image metadata shipped in jars

| Jar | Entry | Bytes | SHA-256 |
|---|---|---|---|
| `app-1.0.jar` | `META-INF/native-image/com.example/app/reachability-metadata.json` | 47 | `cb32c7360ffe32112404d7f92b46d4513419162b93ea16893f5efba3de9a6a4e` |

## Classes that name a lookup API

A class is listed when its constant pool holds the API name as a whole constant; that shows a reference, not that the call is reached.

| Jar | API | Classes | Class names |
|---|---|---|---|
| `angle-9.9.9.jar` | resource | 1 | `example.Loader` |
| `angle-9.9.9.jar` | service | 1 | `example.Loader` |

## Image

| Measure | Value |
|---|---|
| code_area_bytes | 300000 |
| graalvm_version | GraalVM CE fixture |
| image_bytes | 1000000 |
| image_heap_bytes | 600000 |
| image_heap_resources_bytes | 175500 |
| image_heap_resources_count | 7 |
| java_version | 25 |

## Embedded resources

9 records: 7 files, 1 directories, 1 missing (negative) lookups; 175422 bytes, of which 82 bytes match the Feature pattern.

| Attribution | Files | Bytes |
|---|---|---|
| builder-injected | 1 | 107 |
| builder-jdk | 1 | 175216 |
| feature-pattern | 2 | 64 |
| metadata | 2 | 21 |
| other | 1 | 5 |

| Resource | Module | State | Bytes | Source | Attribution: registration origin | Feature pattern |
|---|---|---|---|---|---|---|
| `META-INF/services/java.nio.file.spi.FileSystemProvider` |  | file | 107 | `INJECTED` | builder-injected: `Manually added via RuntimeResourceAccess` | no |
| `composeResources/app.generated.resources/drawable/logo.png` |  | file | 9 | `app-1.0.jar` | metadata: `app-1.0.jar!/META-INF/native-image/com.example/app/reachability-metadata.json` | yes |
| `composeResources/app.generated.resources/font` |  | directory | 9 | `app-1.0.jar` | feature-pattern: `Manually added via RuntimeResourceAccess` | yes |
| `libskiko-macos-arm64.dylib` |  | file | 32 | `skiko-awt-runtime-macos-arm64-9.9.9.jar` | feature-pattern: `Manually added via RuntimeResourceAccess` | yes |
| `libskiko-macos-x64.dylib` |  | file | 32 | `skiko-awt-runtime-macos-arm64-9.9.9.jar` | feature-pattern: `Manually added via RuntimeResourceAccess` | yes |
| `messages.properties` |  | file | 12 | `app-1.0.jar` | metadata: `reachability-metadata.json` | no |
| `messages_en.properties` |  | missing | 0 |  |  | no |
| `other/tool.dat` |  | file | 5 | `app-1.0.jar` | other: `Manually added via RuntimeResourceAccess` | no |
| `java/lang/uniName.dat` | `java.base` | file | 175216 | `jrt:/java.base` | builder-jdk: `Manually added via RuntimeResourceAccess` | no |

Feature-selected jar entries with no embedded file record:

- `composeResources/app.generated.resources/drawable-dark/logo.png`
- `composeResources/app.generated.resources/font/body.ttf`
- `composeResources/app.generated.resources/values-fr-rCA/strings.commonMain.cvr`
- `icudtl.dat`
- `libskiko-linux-arm64.so`
- `libskiko-linux-arm64.so.sha256`
- `libskiko-macos-arm64.dylib.sha256`
- `libskiko-macos-x64.dylib.sha256`
- `skiko-windows-x64.dll`
- `skiko-windows-x64.dll.sha256`
