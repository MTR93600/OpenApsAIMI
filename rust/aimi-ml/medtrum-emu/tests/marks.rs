// Medtrum patch emulator for tests - MTRDIAB
//! The evidence marks of the code against the tables of README.md. A rule that is added to the
//! code without a line in the README, or a guess that is listed and no longer in the code, stops
//! this test.

use std::collections::BTreeSet;

const SOURCES: &[&str] = &[
    include_str!("../src/lib.rs"),
    include_str!("../src/frame.rs"),
    include_str!("../src/wire.rs"),
    include_str!("../src/patch.rs"),
    include_str!("../src/faults.rs"),
];
const README: &str = include_str!("../README.md");

/// Every `<word> <letter><two digits>` in `text`, as `<letter><two digits>`, with repeats. A
/// mark that is followed by ` (a part)` is a second place of a rule that has its mark
/// elsewhere, and is not counted.
fn marks(text: &str, word: &str, letter: char) -> Vec<String> {
    let lead = format!("{word} {letter}");
    text.match_indices(&lead)
        .filter_map(|(at, _)| {
            let rest = &text[at + lead.len()..];
            let digits: String = rest.chars().take_while(char::is_ascii_digit).collect();
            (digits.len() == 2 && !rest[2..].starts_with(" (a part)")).then(|| format!("{letter}{digits}"))
        })
        .collect()
}

/// The marks that the tables of the README list: the first cell of a row.
fn listed(letter: char) -> Vec<String> {
    README
        .lines()
        .filter_map(|line| line.strip_prefix("| "))
        .map(|line| line.split(' ').next().unwrap_or(""))
        .filter(|cell| cell.len() == 3 && cell.starts_with(letter) && cell[1..].chars().all(|c| c.is_ascii_digit()))
        .map(str::to_string)
        .collect()
}

/// The numbers of this letter that are no longer used, from the line of the README that names
/// them. A number is retired when field evidence took the place of the rule, so that an old
/// number never gets a new meaning.
fn retired(letter: char) -> BTreeSet<String> {
    let line = README.lines().find_map(|line| line.strip_prefix("Retired numbers: ")).expect("the README names the retired numbers");
    line.trim_end_matches('.').split(", ").filter(|mark| mark.starts_with(letter)).map(str::to_string).collect()
}

#[test]
fn every_mark_of_the_code_is_in_the_readme_and_the_counts_are_right() {
    let mut counts = Vec::new();
    for (word, letter) in [("SEEN", 'S'), ("DRIVER", 'D'), ("FIELD", 'F'), ("GUESS", 'G')] {
        let in_code: Vec<String> = SOURCES.iter().flat_map(|source| marks(source, word, letter)).collect();
        let code_set: BTreeSet<String> = in_code.iter().cloned().collect();
        assert_eq!(in_code.len(), code_set.len(), "a {word} mark is in the code twice: {in_code:?}");
        let in_readme = listed(letter);
        let readme_set: BTreeSet<String> = in_readme.iter().cloned().collect();
        assert_eq!(in_readme.len(), readme_set.len(), "a {word} mark is in the README twice");
        assert_eq!(code_set, readme_set, "the {word} marks of the code and of the README");
        // The numbers have no hole: 01, 02, ... The retired numbers fill the holes, and no
        // retired number is in the code.
        let mut all = code_set.clone();
        let retired = retired(letter);
        assert!(retired.is_disjoint(&code_set), "a retired {word} number is in the code");
        all.extend(retired);
        let wanted: BTreeSet<String> = (1..=all.len()).map(|number| format!("{letter}{number:02}")).collect();
        assert_eq!(all, wanted, "the {word} marks are numbered from 01 with no hole");
        counts.push(format!("{word} {}", code_set.len()));
    }
    let line = format!("Marks in the code: {}.", counts.join(", "));
    println!("{line}");
    assert!(README.contains(&line), "the README must hold the line: {line}");
}
