{
  description = "{{ description|replace('\\', '\\\\')|replace('"', '\\"') }}";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixpkgs-unstable";
    flake-parts.url = "github:hercules-ci/flake-parts";
    treefmt-nix = {
      url = "github:numtide/treefmt-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    keg = {
      url = "github:conao3/keg.el";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    elsmith = {
      url = "github:conao3/rust-elsmith";
      inputs.nixpkgs.follows = "nixpkgs";
    };
{% if vow %}
    vow = {
      url = "github:conao3/vow.el";
      flake = false;
    };
{% endif %}
  };

  outputs =
    inputs@{ flake-parts, ... }:
    flake-parts.lib.mkFlake { inherit inputs; } {
      systems = [
        "x86_64-linux"
        "aarch64-darwin"
      ];

      imports = [ inputs.treefmt-nix.flakeModule ];

      perSystem =
        { pkgs, system, ... }:
        let
          emacs = pkgs.emacs31;
          withoutTests =
            src:
            pkgs.lib.cleanSourceWith {
              inherit src;
              filter = path: _: baseNameOf path != "test";
            };
{% if vow %}
          vow = emacs.pkgs.trivialBuild {
            pname = "vow";
            version = inputs.vow.shortRev;
            src = withoutTests inputs.vow;
          };
{% endif %}
          pkg = emacs.pkgs.trivialBuild {
            pname = "{{ pkg_name }}";
            version = "0.0.1";
            src = withoutTests ./.;
{% if vow %}
            packageRequires = [ vow ];
{% endif %}
          };
          emacsWithPackage = emacs.pkgs.withPackages (_: [ pkg ]);
        in
        {
          packages.default = pkgs.writeShellApplication {
            name = "{{ pkg_name }}";
            text = ''exec ${emacsWithPackage}/bin/emacs -Q --eval "(require '{{ pkg_name }})" "$@"'';
          };

          devShells.default = pkgs.mkShell {
            packages = [
              emacs
              pkgs.gnumake
              pkgs.jq
              inputs.keg.packages.${system}.default
              (inputs.elsmith.packages.${system}.default.overrideAttrs { doCheck = false; })
            ];
          };

          treefmt.programs.nixfmt.enable = true;
        };
    };
}
