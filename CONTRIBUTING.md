# Contributing

Bug reports and pull requests are welcome.

- **Bugs:** give the Java version, the agent options, a small class that shows the problem, and what you expected.
  A report of something that should be blocked and is not may be a security problem: see [SECURITY.md](SECURITY.md).
- **Changes:** open an issue first for anything large. Add a test to `test/permissionguard`, and run `./build.sh`
  with JDK 25 before you open the pull request.
- **Dependencies:** the library has none, and should stay that way. The classes under `test` with names such as
  `org.springframework` are small stand-ins written for the tests, not copies of those libraries.

Contributions are accepted under the project's licence, Apache 2.0.
