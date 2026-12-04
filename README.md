# Babashka RPM

Unofficial RPM packaging of [Babashka](https://github.com/babashka/babashka) for openSUSE and Fedora (x86_64).

The package uses the official static Linux binary and is built and published through the [openSUSE Build Service](https://build.opensuse.org/package/show/home:Yaser_Amiri:babashka/babashka).

## Installation

[Download and installation instructions](https://software.opensuse.org/download/package?package=babashka&project=home%3AYaser_Amiri%3Ababashka)

Select your distribution and follow the installation instructions.

## Updates

A GitHub Actions workflow checks for new releases every Friday at 19:00 (Europe/Berlin), verifies the SHA-256 checksum and submits the package to OBS.

The workflow can also be triggered manually.

The packaging automation is written in Babashka itself.
