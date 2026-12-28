"""Rough genre of a built-in chart from its artist: the game's tables have none."""
import re

CLASSICAL = re.compile(r"M.reaux|Chopin|Godowsky|Mozart|Rachmanin|Satie|Scriabin|Dvo|Saint-Sa|Alb.niz|Sorabji|Tchaikovsky|Czerny|Vivaldi|Gottschalk|Ravel|Schubert|Debussy|Beyer|Joplin|Hamelin|"
                       r"Henselt|Strauss|Grieg|Schumann|Elgar|Prokofiev|Moszkowski|Stravinsky|Haydn|Kapustin|Bart.k|Sibelius|Liszt|Telemann|Busoni|T.rrega|Verdi|Bohm|Ligeti|Poulenc|Bach|Beethoven|"
                       r"Burgm|Offenbach|Pachelbel|Bizet|Leontovych|Schoenberg|Monti$|Gershwin|Brahms|Mendelssohn|Wagner|Rossini|Paganini|H.ndel|Handel|Clementi|Boccherini|Khachaturian|Holst|Mussorgsky|"
                       r"Rimsky|Alkan|Balakirev|Shostakovich|Volodos|Gould", re.I)
VOCAL = re.compile(r"Red Velvet|BTS|Queen|Eilish|Guns N|Mendes|TWICE|Sheeran|Michael Jackson|Chainsmokers|CHUNG HA|Grande|BLACKPINK|Lennon|Toto|Puth|MOMOLAND|Imagine Dragons|LiSA|XXXTENT|GFRIEND|"
                   r"I-DLE|Metallica|Billy Joel|Lukas Graham|Mariah|Smash Mouth|Marshmello|Gaga|Bazzi|Evanescence|Modern Talking|Maluma|ITZY|Fonsi|MAMAMOO|O-Zone|Eiffel|Yeri|Religious|fripSide|Secret|"
                   r"Akcent|Alan Walker|Rebecca Sugar|Folk", re.I)


def genre(artist): return "classical" if CLASSICAL.search(artist) else "vocal" if VOCAL.search(artist) else "game"
