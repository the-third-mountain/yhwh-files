{ pkgs ? import <nixpkgs> { config = { allowUnfree = true; android_sdk.accept_license = true; }; } }:
let
  sdk = (pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "36" ];
    buildToolsVersions = [ "35.0.0" "36.0.0" ];
    toolsVersion = null;
    cmakeVersions = [];
    includeNDK = false;
    includeEmulator = false;
    includeSystemImages = false;
  }).androidsdk;
  android = "${sdk}/libexec/android-sdk";
in pkgs.mkShell {
  packages = [ pkgs.jdk21 sdk ];
  JAVA_HOME = pkgs.jdk21.home;
  ANDROID_HOME = android;
  GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${android}/build-tools/36.0.0/aapt2";
}
