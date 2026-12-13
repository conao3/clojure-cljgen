;;; {{ pkg_name }}-tests.el --- Test definitions for {{ pkg_name }}  -*- lexical-binding: t; -*-

;; Copyright (C) {{ cljgen.year }}  Naoya Yamashita

;; Author: Naoya Yamashita <conao3@gmail.com>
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

;; Test definitions for `{{ pkg_name }}'.


;;; Code:

(require 'cort)
(require '{{ pkg_name }})

(cort-deftest {{ pkg_name }}/feature
  '((:eq (featurep '{{ pkg_name }}) t)))

;;; {{ pkg_name }}-tests.el ends here
