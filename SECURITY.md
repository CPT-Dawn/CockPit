# Security policy

## Supported versions

Only the latest release gets security fixes. Older versions are not patched.

## Reporting a vulnerability

Please don't open a public issue for a security problem.

Report it privately through GitHub: [open a security advisory](https://github.com/CPT-Dawn/CockPit/security/advisories/new). Include what you found, how to reproduce it and the version or commit you tested.

You can expect a first reply within 7 days. Once a fix is out, you're welcome to be credited in the advisory.

## Checking a release

GitHub Actions makes the releases, and no maintainer signs them. What proves that a file is ours is GitHub's build attestation. It records the repository, the workflow and the branch that built the file. Check it with the [GitHub CLI](https://cli.github.com/):

```sh
gh attestation verify FILE --repo CPT-Dawn/CockPit \
  --signer-workflow CPT-Dawn/CockPit/.github/workflows/release.yml \
  --source-ref refs/heads/main
```

The attestation covers the Host's tarball and the APK on the release page. The APK is unsigned.

Versions up to 1.1.0 have a signed tag (`git verify-tag vX.Y.Z`) and no download. The tag of an automatic release isn't signed, and its message and release notes say so. To check the files of a release that a maintainer made by hand, use `--source-ref refs/tags/vX.Y.Z`.
