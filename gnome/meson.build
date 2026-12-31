# There is nothing to compile: this only puts the files where the desktop looks.
project('satellite-gnome', meson_version: '>= 1.1', license: 'MIT')

app_id = 'io.github.aaronburt.Satellite'
datadir = get_option('datadir')
pkgdatadir = get_option('prefix') / datadir / 'satellite-gnome'

python = import('python').find_installation(
  get_option('python'),
  modules: ['gi'],
)
if python.language_version().version_compare('< 3.11')
  error('Satellite needs Python 3.11 or newer.')
endif

install_subdir(
  'satellite_gnome',
  install_dir: pkgdatadir,
  exclude_directories: ['__pycache__', 'pages/__pycache__'],
)
configure_file(
  input: 'data/satellite-gnome.in',
  output: 'satellite-gnome',
  configuration: {
    'PYTHON': python.full_path(),
    'PKGDATADIR': pkgdatadir,
  },
  install_dir: get_option('bindir'),
  install_mode: 'rwxr-xr-x',
)
# The full path, because ~/.local/bin isn't on every desktop session's PATH.
configure_file(
  input: 'data' / app_id + '.desktop.in',
  output: app_id + '.desktop',
  configuration: {'BINDIR': get_option('prefix') / get_option('bindir')},
  install_dir: datadir / 'applications',
)
install_data(
  'data' / app_id + '.metainfo.xml',
  install_dir: datadir / 'metainfo',
)
install_data(
  'satellite_gnome/data/icons/hicolor/scalable/apps' / app_id + '.svg',
  install_dir: datadir / 'icons/hicolor/scalable/apps',
)
