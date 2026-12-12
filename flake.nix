{
  description = "Flake for dev shell";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-parts.url = "github:hercules-ci/flake-parts";
    sbtix.url = "github:natural-transformation/sbtix/v1.2.8";
    gitignore = {
      url = "github:hercules-ci/gitignore.nix";
      # Use the same nixpkgs
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs = inputs@{ nixpkgs, flake-parts, sbtix, gitignore, ... }:
    flake-parts.lib.mkFlake { inherit inputs; } {
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" ];
      perSystem = { config, self', inputs', pkgs, system, ... }: 
      let
        javaPkgs = version: import nixpkgs {
          inherit system;
          overlays = [ (self: super: let
            jdk = if version == "21" then import ./nix/jdk21.nix { pkgs = super; }
              else super."jdk${version}";
          in {
            inherit jdk;
            jre = jdk;
            sbt = import ./nix/sbt.nix {
              pkgs = super;
              jre = jdk;
            };
          }) ];
        };
        newPkgs = javaPkgs "21";
        # Import the sbtix.nix file directly, not the flake's default.nix (which is a stub)
        sbtixPkg = newPkgs.callPackage "${sbtix}/plugin/nix-exprs/sbtix.nix" {
          # sbtix 1.2.8 uses the old fold alias, removed by current nixpkgs.
          lib = newPkgs.lib // { fold = newPkgs.lib.foldr; };
        };
        # Get the sbtix CLI tool from the flake for devShell
        sbtixCli = inputs'.sbtix.packages.sbtix;
        javaShell = version: let
          tools = javaPkgs version;
          managedSbtix = import ./nix/sbtix.nix {
            pkgs = tools;
            original = sbtixCli;
            originalSbt = sbtix.inputs.nixpkgs.legacyPackages.${system}.sbt;
            sbt = tools.sbt;
          };
        in tools.mkShell {
          nativeBuildInputs = [ tools.sbt managedSbtix tools.jdk tools.python3 tools.osv-scanner tools.gnupg ];
          JAVA_HOME = "${tools.jdk}";
          AVRO4S_SBT_BOOT_SOURCE = "${tools.sbt.bootstrap}";
          AVRO4S_SBT_LAUNCH_JAR = tools.sbt.launcher;
          # Set NIX_PATH so nix-build in build.sh uses the same packages as nix build.
          NIX_PATH = "nixpkgs=${inputs.nixpkgs}";
        };
      in {
        # Make packages.default lazy - wrap in a function that's only called when needed
        # This prevents it from being evaluated when only devShells is needed
        packages.default = (import ./default.nix { 
          pkgs = newPkgs; 
          gitignore = gitignore.lib;
          sbtix = sbtixPkg;
        });

        devShells = {
          default = javaShell "21";
          java21 = javaShell "21";
          java25 = javaShell "25";
          # Run the Java 21 benchmark artifacts with the same JVM vendor on 25.
          # The regular build and CI toolchains stay pinned independently.
          benchmark25 = newPkgs.mkShell {
            nativeBuildInputs = [ newPkgs.temurin-bin-25 newPkgs.python3 ];
            JAVA_HOME = "${newPkgs.temurin-bin-25}";
          };
        };
      };
     
      flake = {
        # The usual flake attributes can be defined here, including system-
        # agnostic ones like nixosModule and system-enumerating ones, although
        # those are more easily expressed in perSystem.
      };
    };
}
