#[path="../src/appearance.rs"] mod appearance;
#[test] fn workspace_names_unique(){let mut names=appearance::WORKSPACES.to_vec();names.sort();names.dedup();assert_eq!(names.len(),appearance::WORKSPACES.len());}
