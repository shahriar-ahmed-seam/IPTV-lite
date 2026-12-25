use serde::{Deserialize, Serialize};
use crate::guide;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Channel {
    pub name: String,
    pub url: String,
    pub group: String,
    pub logo: Option<String>,
    pub title: String,
    pub key: String,
    pub topic: String,
    pub search: String,
    pub bangla: bool,
}

impl Channel {
    pub fn new(
        name: impl Into<String>,
        url: impl Into<String>,
        group: impl Into<String>,
        logo: Option<String>,
    ) -> Self {
        let name = name.into();
        let url = url.into();
        let group_raw = group.into();
        let group = if group_raw.is_empty() {
            "Other".to_string()
        } else {
            group_raw
        };
        let logo = logo.and_then(|l| if l.is_empty() { None } else { Some(l) });
        let title = guide::title(&name);
        let key = title.to_lowercase();
        let search = format!("{} {}", guide::search_key(&name), guide::search_key(&title));
        let bangla = guide::is_bangla(&name, &group, &title);
        let topic = guide::topic(&name, &group).to_string();

        Self {
            name,
            url,
            group,
            logo,
            title,
            key,
            topic,
            search,
            bangla,
        }
    }

    pub fn matches(&self, tab: &str) -> bool {
        guide::matches_tab(self, tab)
    }

    /// Merge fresher metadata (better logo/group/name) for the same URL.
    pub fn merge_metadata(&self, fresher: &Channel) -> Option<Channel> {
        if self.url != fresher.url {
            return None;
        }
        let next_name = if !fresher.name.is_empty() {
            fresher.name.as_str()
        } else {
            self.name.as_str()
        };
        let next_group = if !fresher.group.is_empty()
            && fresher.group != "Other"
            && fresher.group != "Favorites"
        {
            fresher.group.as_str()
        } else {
            self.group.as_str()
        };
        let next_logo = fresher.logo.as_ref().or(self.logo.as_ref()).cloned();

        if next_name == self.name && next_group == self.group && next_logo == self.logo {
            None
        } else {
            Some(Channel::new(next_name, self.url.clone(), next_group, next_logo))
        }
    }
}
