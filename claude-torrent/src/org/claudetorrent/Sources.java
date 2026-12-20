package org.claudetorrent;

/**
 * The official pages the "Open-source releases" search reads. Each page is fetched and its
 * .torrent and magnet links are read fresh, so a new release shows up without an app update.
 * Every address here was checked on 19 December 2026. Add or remove lines freely:
 * name, search words, page address.
 */
public final class Sources {
    public static final String[][] RELEASE_PAGES = {
        {"Ubuntu 26.04", "ubuntu linux", "https://releases.ubuntu.com/26.04/"},
        {"Ubuntu 24.04", "ubuntu linux", "https://releases.ubuntu.com/24.04/"},
        {"Kubuntu 24.04", "kubuntu ubuntu kde linux", "https://cdimage.ubuntu.com/kubuntu/releases/24.04/release/"},
        {"Debian CD", "debian linux", "https://cdimage.debian.org/debian-cd/current/amd64/bt-cd/"},
        {"Debian DVD", "debian linux", "https://cdimage.debian.org/debian-cd/current/amd64/bt-dvd/"},
        {"Fedora", "fedora linux", "https://torrent.fedoraproject.org/torrents/"},
        {"Arch Linux", "arch archlinux linux", "https://archlinux.org/download/"},
        {"Kali Linux", "kali linux", "https://cdimage.kali.org/current/"},
    };
}
