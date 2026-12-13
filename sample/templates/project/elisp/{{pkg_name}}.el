{% set emacs_version = '31.1' if vow and (emacs_min|split('.'))[0]|int < 31 else emacs_min %}
;;; {{ pkg_name }}.el --- {{ description }}  -*- lexical-binding: t; -*-

;; Copyright (C) {{ cljgen.year }}  Naoya Yamashita

;; Author: Naoya Yamashita <conao3@gmail.com>
;; Version: 0.0.1
;; Keywords: convenience
;; Package-Requires: ((emacs "{{ emacs_version }}"){{ ' (vow "0.0.1")' if vow else '' }})
;; URL: https://github.com/conao3/{{ pkg_name }}.el

;; This program is free software: you can redistribute it and/or modify
;; it under the terms of the GNU General Public License as published by
;; the Free Software Foundation, either version 3 of the License, or
;; (at your option) any later version.

;; This program is distributed in the hope that it will be useful,
;; but WITHOUT ANY WARRANTY; without even the implied warranty of
;; MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
;; GNU General Public License for more details.

;; You should have received a copy of the GNU General Public License
;; along with this program.  If not, see <https://www.gnu.org/licenses/>.

;;; Commentary:

;; {{ description }}.


;;; Code:

{% if vow %}
(require 'vow)

{% endif %}
(defgroup {{ pkg_name }} nil
  "{{ description|replace('\\', '\\\\')|replace('"', '\\"') }}."
  :group 'convenience
  :link '(url-link :tag "Github" "https://github.com/conao3/{{ pkg_name }}.el"))

(provide '{{ pkg_name }})

;;; {{ pkg_name }}.el ends here
