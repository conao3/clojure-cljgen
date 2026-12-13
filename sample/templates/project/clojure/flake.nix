{
  description = "{{ repo_name }}";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixpkgs-unstable";
    flake-parts.url = "github:hercules-ci/flake-parts";
    treefmt-nix = {
      url = "github:numtide/treefmt-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    clj-nix = {
      url = "github:jlesquembre/clj-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs =
    inputs@{
      flake-parts,
      treefmt-nix,
      clj-nix,
      ...
    }:
    flake-parts.lib.mkFlake { inherit inputs; } {
      imports = [ treefmt-nix.flakeModule ];
      systems = [
        "x86_64-linux"
        "aarch64-darwin"
      ];

      perSystem =
        { pkgs, system, ... }:
        let
          cljpkgs = clj-nix.packages.${system};
        in
        {
          packages = rec {
            default = native;
            inherit (cljpkgs) deps-lock;

            jar = cljpkgs.mkCljBin {
              projectSrc = ./.;
              name = "com.github.conao3/{{ repo_name }}";
              main-ns = "{{ repo_name }}.core";
              jdkRunner = pkgs.jdk25_headless;
            };

            native = cljpkgs.mkGraalBin {
              cljDrv = jar;
              src = "${jar.lib}/${jar.artifactId}-${jar.version}.jar";
            };
          };

          devShells.default = pkgs.mkShell {
            packages = [
              pkgs.jdk25
              (pkgs.clojure.override { jdk = pkgs.jdk25; })
              pkgs.cljstyle
              pkgs.clj-kondo
              pkgs.gnumake
            ];
          };

          treefmt = {
            projectRootFile = "flake.nix";
            programs.nixfmt.enable = true;
            settings.formatter.cljstyle = {
              command = pkgs.lib.getExe pkgs.cljstyle;
              options = [ "fix" ];
              includes = [
                "*.clj"
                "*.cljc"
                "*.cljs"
                "*.edn"
              ];
            };
          };
        };
    };
}
