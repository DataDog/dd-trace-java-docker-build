# dd-trace-java-docker-build

This repository holds the original Docker images for continuous integration jobs in [dd-trace-java](https://github.com/datadog/dd-trace-java).

## Usage

Pre-built images are available in the [GitHub Container Registry](https://github.com/DataDog/dd-trace-java-docker-build/pkgs/container/dd-trace-java-docker-build).

Image variants are available on a per JDK basis:
- The `base` variant and its aliases - `8`, `11`, `17`, `21`, `25`, and `tip` - contain the base Amazon Corretto JDK 8, 11, 17, 21, 25, and 27 releases. The `tip` alias currently refers to JDK 27.
- The `zulu8`, `zulu11`, `oracle8`, `ibm8`, `semeru8`, `semeru11`, `semeru17`, `graalvm17`, `graalvm21`, and `graalvm25` variants each contain the base JDKs in addition to the specific JDK from their name.
- The `latest` variant contains the base JDKs and all of the specific JDKs above.
- EA JDK `28` is currently being tested. <!-- Java 28 TODO: remove this line after GA -->

All variants are published as multi-arch manifests covering `linux/amd64` and `linux/arm64`, so the same tag (e.g. `base`, `zulu8`, `tip`) resolves to the correct image for the host architecture.
The `7` and `ibm8` variants are amd64-only because the upstream JDK images are not available for arm64;
`docker pull` for those tags on arm64 will fail.

Images are tagged with `ci-` prefixes via the [Tag new images version](https://github.com/DataDog/dd-trace-java-docker-build/actions/workflows/docker-tag.yml) workflow, which runs quarterly on `master` and when manually triggered.
A **48-hour cooldown** is enforced: the workflow verifies that all external upstream dependencies (Amazon Corretto, Azul Zulu, IBM Semeru, GraalVM, etc.) referenced in the Dockerfile were built at least 48 hours ago before tagging.
This ensures that upstream images have had sufficient time for vulnerability scans and community review before being CI use. On completion, it automatically triggers the [Update mirror digests for ci-* images](https://github.com/DataDog/dd-trace-java-docker-build/actions/workflows/update-mirror-digests.yml) workflow,
which opens a PR in [ddoghq/images](https://github.com/ddoghq/images) updating the pinned `ci-*` mirror image digests.
Once that PR is merged, `dd-trace-java` CI picks up the updated images from `registry.ddbuild.io`. Images are mirrored in `registry.ddbuild.io` to ensure they are signed before use in CI.

## Development

To build all the Docker images:

```bash
./build
```

To build the arm64 Docker images:

```bash
PLATFORM=linux/arm64 ./build
```

On an amd64 host this requires QEMU emulation set up for Docker (`docker run --privileged --rm tonistiigi/binfmt --install all` if not already configured); arm64 hosts build natively.

And then check the built images:

```bash
./build --test
```

Images are named `<image name>:<tag prefix><variant>`.
The image name defaults to `ghcr.io/datadog/dd-trace-java-docker-build`, and the tag prefix defaults to the sanitized branch name followed by `-`, or nothing on `master`.
Pass `--image-name <name>` or `--tag-prefix <prefix>` to change them, or set the `IMAGE_NAME` or `TAG_PREFIX` environment variables; the flags take precedence.
dd-trace-java's GitLab pipeline uses both to publish its CI images to `registry.ddbuild.io`.
It pushes each platform's images by digest, then creates the multi-arch tags from both digest sets:

```bash
# On an amd64 runner, then on an arm64 runner with PLATFORM=linux/arm64
docker buildx create --driver docker-container --use --bootstrap # pushing by digest needs it
./build --image-name registry.example.com/java-builder --tag-prefix abc123-
./build --image-name registry.example.com/java-builder --tag-prefix abc123- --push
# With both runners' DIGESTS_DIR files collected
./build --image-name registry.example.com/java-builder --tag-prefix abc123- --merge
```

`./build --list-variants` prints every published variant, one per line, and `./build --help` lists every command and option.

## Testing

Images are built per PR for ease in testing. These test images are prefixed with `N_merge-`, where N is the PR number. See the [GitHub Container Registry](https://github.com/DataDog/dd-trace-java-docker-build/pkgs/container/dd-trace-java-docker-build) for examples.

`dd-trace-java` CI builds its Gradle job images from this repository at the branch or commit set in `CI_BUILDER_SOURCE_REF` (`.gitlab/ci-builder-image.yml`).
It reuses the images while that commit and its own `.gitlab/ci-builder-image.sh` stay the same.
To test changes in `dd-trace-java` CI:

1. Open a PR in [DataDog/dd-trace-java-docker-build](https://github.com/DataDog/dd-trace-java-docker-build) with the changes you want to test. Let's say these changes are made in PR #N on branch `my-branch`.
2. Open a PR in [DataDog/dd-trace-java](https://github.com/DataDog/dd-trace-java) that sets `CI_BUILDER_SOURCE_REF: "my-branch"` in `.gitlab/ci-builder-image.yml`. Each pipeline builds and signs the images for the latest commit of `my-branch` in `registry.ddbuild.io`, unless they already exist.
3. When the test images look good and `DataDog/dd-trace-java` CI is green, merge your `DataDog/dd-trace-java-docker-build` PR #N, and close the test `DataDog/dd-trace-java` PR.

A few `dd-trace-java` jobs still use the `ci-*` images mirrored from the GitHub Container Registry.
To update them, run the [Tag new images version](https://github.com/DataDog/dd-trace-java-docker-build/actions/workflows/docker-tag.yml) workflow. **Note:** The workflow enforces a 48-hour cooldown on external upstream dependencies - it will fail if any upstream image (Amazon Corretto, Azul Zulu, IBM Semeru, GraalVM, etc.) was rebuilt less than 48 hours ago. If the workflow fails, check the logs to see which dependency is too new, and retry after the cooldown has elapsed. This check can also be skipped when manually triggering the workflow. On success, the [Update mirror digests for ci-* images](https://github.com/DataDog/dd-trace-java-docker-build/actions/workflows/update-mirror-digests.yml) workflow will automatically open a PR in `ddoghq/images`, updating the pinned `ci-*` digests. `dd-trace-java` CI should automatically pick up these updated images a few minutes after the PR is merged.
